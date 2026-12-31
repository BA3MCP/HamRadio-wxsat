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
 * 卫星成像：读 Minecraft 地形。
 *
 * <p>尺度按现实走：1 格 = 1 米。每颗星一幅图能拍多大由它自己的幅宽决定——
 * APT 909 像素 × 4 km、LRPT 909 × 3 km、HRIT 扇区 909 × 16 km。极轨成像逐行取该行时刻的
 * TLE 星下点位置与轨道航向，沿垂直轨道方向铺像素；按真实行速率推进（默认 0.5 秒/行）。
 * 静止轨道 HRIT 以观测站为中心截取可见扇区，在扫描周期内逐行铺出。
 *
 * <p>成像只通过非阻塞的 {@code getChunkNow} 读取当前已加载的区块，不在服务端 tick
 * 线程上同步生成未加载区块；未加载像素先按缺块处理，区块就绪后的下一次成像会正常采到。
 * 屏障、光源、结构空位这些没有地图色的方块一律跳过，往下找第一个有颜色的方块——这就是以前整块发黑的根因。
 *
 * <p>云是叠在地形上的：可见光按云量提亮，红外按云顶降温。地形、海岸线、
 * 昼夜都来自世界本身。
 */
public final class Images {
    static final int N = Signal.SIZE;
    static final int LIMIT = 8;
    /** 一次过境 120 行 ≈ 60 秒。 */
    static final int ROWS = 120;
    static final int W = Apt.VIDEO;

    public record Product(String id, String sat, long utc, int missingRows, int missingPixels, byte[] visible, byte[] infrared, byte[] land, String dropped, String downlink, String fecInfo) {
        public Product {
            if (downlink == null) downlink = "APT";
            if (fecInfo == null) fecInfo = "";
        }
        public Product(String id, String sat, long utc, int missingRows, int missingPixels, byte[] visible, byte[] infrared, byte[] land, String dropped) {
            this(id, sat, utc, missingRows, missingPixels, visible, infrared, land, dropped, "APT", "");
        }
        public int pixel(int mode, int index) {
            if (index < 0 || index >= N * N) return 0;
            int row = index / N;
            return Signal.pixel(mode, Byte.toUnsignedInt(visible[index]), Byte.toUnsignedInt(infrared[index]), Byte.toUnsignedInt(land[index]), dropped.charAt(row) == '1');
        }

        public static int size() { return N; }

        boolean valid() {
            return visible != null && infrared != null && land != null && dropped != null
                    && visible.length == N * N && infrared.length == N * N && land.length == N * N && dropped.length() == N;
        }
    }

    /** 每种下行各自的星下点像素间距，单位米（也就是格）。 */
    static double pixelMetres(String mode) {
        return switch (mode == null ? "" : mode) {
            case "LRPT" -> 3000;
            case "AHRPT" -> 3200;
            case "HRIT" -> 16000;
            default -> 4000;
        };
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
        final byte[][] a = new byte[ROWS][W];
        final byte[][] b = new byte[ROWS][W];
        final byte[][] m = new byte[ROWS][W];
        final boolean[] ok = new boolean[ROWS];
        int row, col, bad, sample;
        double bearing;
        double pixel = 4000;
        long startMillis;
        int rsCorrected, rsUncorrected, segLost, segOk, nightRows;
        String lastStage = "待机";

        Scan(BlockPos pos, long utc) { this(pos, utc, "APT", 0.5, false, null, 4.0, Geo.latOf(pos.getZ()), Geo.lonOf(pos.getX())); }

        Scan(BlockPos pos, long utc, String mode, double rowSeconds, boolean geo, radio.orbit.Orbit orbit, double threshold, double centerLat, double centerLon) {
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
            this.bearing = 0;
        }

        boolean full() { return row == ROWS; }

        /** Due rows are driven by real elapsed time (default 0.5 s/line) and bounded per tick by CPU budget. */
        void advance(ServerLevel level, RowSignal signal, long budgetNanos) {
            long end = System.nanoTime() + budgetNanos;
            long elapsedMs = Math.max(0, System.currentTimeMillis() - startMillis);
            int targetRow = Math.min(ROWS, (int) Math.floor(elapsedMs / (rowSeconds * 1000.0)) + 1);
            while (row < targetRow && row < ROWS && System.nanoTime() < end) {
                double rowSec = started + row * rowSeconds;
                double rowSn = signal.snrAt((long) Math.floor(rowSec));
                sampleRow(level, rowSec);
                decodeRow(rowSn, (long) Math.floor(rowSec));
                row++;
                col = 0;
            }
        }

        /** Keep old signature safe for any external caller; uses fixed SNR for time-driven rows. */
        void step(ServerLevel level, Orbits.Sat sat, double snr, long millisLimit) { advance(level, t -> snr, millisLimit); }

        private double[] rowCrossTrackHeading(double rowSec) {
            if (!geo && orbit != null) {
                var sp = Orbits.subPointAt(orbit, rowSec);
                double[] sA = Orbits.subPointAt(orbit, rowSec - 3); double[] sB = Orbits.subPointAt(orbit, rowSec + 3);
                if (sp != null && sA != null && sB != null) {
                    bearing = Geo.bearing(sA[0], sA[1], sB[0], sB[1]);
                    return sp;
                }
            }
            return new double[] {centerLat, centerLon, 0};
        }

        private void sampleRow(ServerLevel level, double rowSec) {
            double[] sp = rowCrossTrackHeading(rowSec);
            double hRad = Math.toRadians(bearing);
            for (int c = 0; c < W; c++) {
                double crossM = (c - (W - 1) / 2.0) * pixel;
                double northM, eastM;
                if (!geo && orbit != null) {
                    // Cross-track perpendicular to satellite ground track, centered on sub-satellite point.
                    northM = -Math.sin(hRad) * crossM;
                    eastM = Math.cos(hRad) * crossM;
                } else {
                    bearing = 0;
                    northM = (row - ROWS / 2.0) * pixel * 0.9;
                    eastM = crossM;
                }
                double[] ll = Geo.offset(sp[0], sp[1], northM, eastM);
                int x = (int) Math.round(Geo.xOf(ll[1])), z = (int) Math.round(Geo.zOf(ll[0]));
                samplePixel(level, x, z, ll[0], ll[1], (long) Math.floor(rowSec * 1000L), row, c);
            }
        }

        private void samplePixel(ServerLevel level, int x, int z, double lat, double lon, long utcMs, int r, int c) {
            byte vis = Signal.MISSING, ir = Signal.MISSING, mat = 0;
            // 非阻塞读取已加载区块：不在成像预算内触发世界生成，未加载像素保留紫色缺块
            var chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            if (chunk != null) {
                int sy = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15);
                BlockState state = null;
                var cursor = new BlockPos.MutableBlockPos();
                for (int k = 0; k < 6 && sy > level.getMinY(); k++, sy--) {
                    cursor.set(x, sy, z);
                    var s = chunk.getBlockState(cursor);
                    if (s.getMapColor(level, cursor) != MapColor.NONE) { state = s; break; }
                }
                if (state != null) {
                    boolean fluid = !state.getFluidState().isEmpty();
                    mat = (byte) (fluid ? (state.is(Blocks.LAVA) ? 3 : 1)
                            : state.is(BlockTags.SNOW) ? 2
                            : state.is(BlockTags.LEAVES) || state.is(Blocks.GRASS_BLOCK) ? 4
                            : state.is(Blocks.SAND) || state.is(Blocks.RED_SAND) ? 5 : 0);
                    int color = state.getMapColor(level, cursor).col;
                    int lum = (int) (.2126 * (color >> 16 & 255) + .7152 * (color >> 8 & 255) + .0722 * (color & 255));
                    long utcSec = utcMs / 1000L;
                    double cloud = Earth.cloud(lat, lon, utcSec);
                    double sun = Geo.sunUp(lat, lon, utcSec);
                    if (fluid) lum = state.is(Blocks.LAVA) ? 200 : 40;
                    double refl = (lum / 255.0) * (1 - cloud * 0.75) + 0.80 * cloud;
                    vis = (byte) Math.clamp(Math.round(refl * (0.06 + 0.94 * sun) * 255), 0, 254);
                    double ground = 292 - Math.max(0, sy - 64) * 0.0085 - Math.max(0, 64 - sy) * 0.002;
                    double top = ground - 52 * cloud;
                    ir = (byte) Math.clamp(Math.round((1 - (top - 198) / 96.0) * 255), 0, 254);
                }
            }
            a[r][c] = vis;
            b[r][c] = ir;
            m[r][c] = mat;
        }

        private void decodeRow(double snr, long rowUtcSec) {
            byte[] va = a[row], vb = b[row], vm = m[row];
            boolean[] wasMissing = new boolean[W];
            for (int c = 0; c < W; c++) {
                if (va[c] == Signal.MISSING) { wasMissing[c] = true; vm[c] = 0; vb[c] = Signal.MISSING; }
            }
            var rnd = new SplittableRandom(seed + row * 0x9E37L);
            double amp = 0.35 + 0.65 * Math.clamp((snr + 6) / 24.0, 0, 1);
            if (mode.equals("LRPT")) {
                var res = DigitalLink.lrptRow(va, vb, vm, snr, threshold, seed + row * 0x51F15EEL, W);
                for (int c = 0; c < W; c++) if (wasMissing[c]) va[c] = Signal.MISSING;
                ok[row] = res.rowLocked();
                rsCorrected += res.rsCorrected(); rsUncorrected += res.uncorrectableUnits(); lastStage = res.stage();
                if (!ok[row]) bad++;
            } else if (mode.equals("HRIT")) {
                var res = DigitalLink.hritRow(va, vb, vm, snr, threshold, seed + row * 0x7F4A7C15L, W);
                ok[row] = res.rowLocked();
                segLost += res.uncorrectableUnits(); segOk += res.unitsOk(); lastStage = res.stage();
                if (!ok[row]) bad++;
            } else {
                // APT: nighttime channels A & B both carry infrared (NOAA night mode); daytime A visible, B infrared.
                double sun = Geo.sunUp(centerLat, centerLon, rowUtcSec);
                boolean night = sun < 0.03;
                if (night) nightRows++;
                var tele = new byte[Apt.TELE];
                tele[0] = 0x7e; tele[1] = 0x7e; tele[2] = 0x7e;
                for (int k = 3; k < Apt.TELE; k++) tele[k] = (byte) ((seed >>> (k % 8)) & 0x0f);
                byte[] ta = new byte[W], tb = new byte[W];
                for (int c = 0; c < W; c++) {
                    byte srcA = night ? vb[c] : va[c];
                    ta[c] = srcA == Signal.MISSING ? 0 : srcA;
                    tb[c] = vb[c] == Signal.MISSING ? 0 : vb[c];
                }
                var rx = Apt.demodulateSearched(Apt.modulate(new Apt.Line(ta, tb, tele), amp, snr, rnd), amp);
                ok[row] = rx.line() != null;
                if (rx.line() == null) { bad++; lastStage = "APT 同步丢失（丢行）"; }
                else {
                    lastStage = rx.shift() != 0 ? "APT 锁定偏移 " + rx.shift() + " 采样（行倾斜）" : "APT 1040 Hz 同步锁定";
                    for (int c = 0; c < W; c++) {
                        if (!wasMissing[c]) { va[c] = rx.line().a()[c]; vb[c] = rx.line().b()[c]; }
                    }
                }
            }
            for (int c = 0; c < W; c++) if (va[c] != Signal.MISSING) { sample = Byte.toUnsignedInt(va[c]); break; }
        }

        Product decode(String sat) {
            var vis = new byte[N * N];
            var ir = new byte[N * N];
            var mat = new byte[N * N];
            Arrays.fill(vis, Signal.MISSING);
            Arrays.fill(ir, Signal.MISSING);
            int missing = 0, gaps = 0;
            var dropped = new StringBuilder(N);
            for (int r = 0; r < N; r++) {
                int src = Math.min(ROWS - 1, r * ROWS / N);
                boolean lineBad = !ok[src];
                dropped.append(lineBad ? '1' : '0');
                if (lineBad) {
                    gaps++;
                    missing += N;
                    continue;
                }
                for (int c = 0; c < N; c++) {
                    int sc = Math.min(W - 1, c * W / N);
                    int idx = r * N + c;
                    vis[idx] = a[src][sc];
                    ir[idx] = b[src][sc];
                    mat[idx] = m[src][sc];
                    if (vis[idx] == Signal.MISSING) missing++;
                }
            }
            String fec;
            if (mode.equals("LRPT")) fec = "RS 已纠码字 " + rsCorrected + " · 不可纠突发 " + rsUncorrected + " 块 · " + lastStage;
            else if (mode.equals("HRIT")) fec = "段校验通过 " + segOk + " / 丢弃 " + segLost + " 段 · " + lastStage;
            else fec = "1040 Hz 同步相关解调 · 丢行 " + bad + (nightRows > 0 ? " · 夜间 A/B 双红外通道" : " · 白天 A 可见 B 红外");
            return new Product(id.toString(), sat, started, gaps, missing, vis, ir, mat, dropped.toString(), mode, fec);
        }

        /** 原始分辨率 PNG。 */
        boolean png(Path file) {
            var img = new BufferedImage(W, ROWS, BufferedImage.TYPE_INT_RGB);
            for (int r = 0; r < ROWS; r++) {
                for (int c = 0; c < W; c++) {
                    int v = Byte.toUnsignedInt(a[r][c]);
                    img.setRGB(c, r, ok[r] && a[r][c] != Signal.MISSING ? 0xff000000 | (v * 0x010101) : 0x792248);
                }
            }
            try {
                if (file.getParent() != null) Files.createDirectories(file.getParent());
                Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
                ImageIO.write(img, "PNG", tmp.toFile());
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                return true;
            } catch (IOException e) {
                return false;
            }
        }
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
            var files = list.filter(q -> q.getFileName().toString().endsWith(".json"))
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
            if (Files.size(path) > 140_000) return null;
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

    static boolean save(MinecraftServer server, UUID owner, Product product) {
        Path dir = gallery(server, owner);
        try {
            Files.createDirectories(dir);
            var path = dir.resolve(product.id + ".json");
            Files.writeString(path, Protocol.JSON.toJson(product), StandardOpenOption.CREATE_NEW);
            try (var ls = Files.list(dir)) {
                for (var q : ls.filter(x -> x.getFileName().toString().endsWith(".json"))
                        .sorted(Comparator.comparingLong(Images::modified).reversed()).skip(LIMIT).toList()) {
                    Files.deleteIfExists(q);
                    Files.deleteIfExists(q.resolveSibling(q.getFileName().toString().replace(".json", ".png")));
                }
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    static Map<String, Object> packet(Product p) {
        Base64.Encoder enc = Base64.getEncoder();
        var m = new LinkedHashMap<String, Object>();
        m.put("id", p.id); m.put("sat", p.sat); m.put("utc", p.utc); m.put("rows", p.missingRows); m.put("pixels", p.missingPixels);
        m.put("visible", enc.encodeToString(p.visible)); m.put("infrared", enc.encodeToString(p.infrared));
        m.put("land", enc.encodeToString(p.land)); m.put("drops", p.dropped);
        m.put("downlink", p.downlink); m.put("fec", p.fecInfo);
        return m;
    }

    private Images() {}
}

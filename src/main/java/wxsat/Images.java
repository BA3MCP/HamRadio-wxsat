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
 * APT 909 像素 × 4 km = 3636 km，LRPT 909 × 3 km，AHRPT 909 × 3.2 km，
 * HRIT 全盘 909 × 16 km。所以像素间距就是 4000 / 3000 / 3200 / 16000 格，
 * 一行前进 0.9 个像素间距，与 2 行/秒、7 km/s 的地面速度对得上。
 *
 * <p>成像前先看区块在不在，不在就先取一次（
 * {@code level.getChunk}），再取样高度与地图色。屏障、光源、结构空位这些没有
 * 地图色的方块一律跳过，往下找第一个有颜色的方块——这就是以前整块发黑的根因。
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
    /** 每次录制最多新加载多少区块；超出的像素按缺块处理，避免把服务器拖死。 */
    static final int CHUNK_BUDGET = 8192;

    public record Product(String id, String sat, long utc, int missingRows, int missingPixels, byte[] visible, byte[] infrared, byte[] land, String dropped) {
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

    static final class Scan {
        final UUID id = UUID.randomUUID();
        final BlockPos pos;
        final long started;
        final long seed;
        final byte[][] a = new byte[ROWS][W];
        final byte[][] b = new byte[ROWS][W];
        final byte[][] m = new byte[ROWS][W];
        final boolean[] ok = new boolean[ROWS];
        int row, col, bad, sample, loaded;
        double bearing;
        double pixel = 4000;
        /** 轨道走向，0 为正北。地面站按卫星方位角喂进来。 */
        double rowMetres() { return pixel * 0.9; }

        Scan(BlockPos pos, long utc) {
            this.pos = pos;
            this.started = utc;
            this.seed = id.getMostSignificantBits() ^ utc;
        }

        boolean full() { return row == ROWS; }

        void step(ServerLevel level, Orbits.Sat sat, double snr, long millisLimit) {
            if (sat != null) pixel = pixelMetres(sat.mode());
            long end = System.nanoTime() + millisLimit;
            while (row < ROWS && System.nanoTime() < end) {
                while (col < W && System.nanoTime() < end) {
                    sample(level, col);
                    col++;
                }
                if (col == W) {
                    finishRow(level, snr);
                    row++;
                    col = 0;
                }
            }
        }

        private void sample(ServerLevel level, int c) {
            long utc = started + (long) row * 500L;
            double ec = (c - (W - 1) / 2.0) * pixel;
            double nr = (row - ROWS / 2.0) * rowMetres();
            double cosB = Math.cos(Math.toRadians(bearing)), sinB = Math.sin(Math.toRadians(bearing));
            int x = pos.getX() + (int) Math.round(nr * sinB + ec * cosB);
            int z = pos.getZ() + (int) Math.round(nr * cosB - ec * sinB);
            byte vis = Signal.MISSING, ir = Signal.MISSING, mat = 0;
            var base = new BlockPos(x, pos.getY(), z);
            if (!level.hasChunkAt(base) && loaded < CHUNK_BUDGET) {
                // 未加载就先取一次，加载成功才算预算花掉一格
                try {
                    level.getChunk(x >> 4, z >> 4);
                    loaded++;
                } catch (Throwable ignored) {
                    // 生成失败按缺块处理
                }
            }
            if (level.hasChunkAt(base)) {
                int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                BlockState state = null;
                int sy = y;
                // 屏障、光源、结构空位没有地图色，往下找第一个有颜色的方块
                for (int k = 0; k < 6 && sy > level.getMinY(); k++, sy--) {
                    var p = new BlockPos(x, sy, z);
                    var s = level.getBlockState(p);
                    if (s.getMapColor(level, p) != MapColor.NONE) {
                        state = s;
                        break;
                    }
                }
                if (state != null) {
                    var p = new BlockPos(x, sy, z);
                    boolean fluid = !state.getFluidState().isEmpty();
                    mat = (byte) (fluid ? (state.is(Blocks.LAVA) ? 3 : 1)
                            : state.is(BlockTags.SNOW) ? 2
                            : state.is(BlockTags.LEAVES) || state.is(Blocks.GRASS_BLOCK) ? 4
                            : state.is(Blocks.SAND) || state.is(Blocks.RED_SAND) ? 5 : 0);
                    int color = state.getMapColor(level, p).col;
                    int lum = (int) (.2126 * (color >> 16 & 255) + .7152 * (color >> 8 & 255) + .0722 * (color & 255));
                    double lat = Geo.latOf(z), lon = Geo.lonOf(x);
                    double cloud = Earth.cloud(lat, lon, utc);
                    double sun = Geo.sunUp(lat, lon, utc);
                    if (fluid) lum = state.is(Blocks.LAVA) ? 200 : 40;
                    double refl = (lum / 255.0) * (1 - cloud * 0.75) + 0.80 * cloud;
                    vis = (byte) Math.clamp(Math.round(refl * (0.06 + 0.94 * sun) * 255), 0, 254);
                    double ground = 292 - Math.max(0, sy - 64) * 0.0085 - Math.max(0, 64 - sy) * 0.002;
                    double top = ground - 52 * cloud;
                    ir = (byte) Math.clamp(Math.round((1 - (top - 198) / 96.0) * 255), 0, 254);
                }
            }
            a[row][c] = vis;
            b[row][c] = ir;
            m[row][c] = mat;
        }

        private void finishRow(ServerLevel level, double snr) {
            byte[] va = a[row], vb = b[row], vm = m[row];
            for (int c = 0; c < W; c++) {
                if (va[c] == Signal.MISSING) { vm[c] = 0; vb[c] = Signal.MISSING; }
            }
            var tele = new byte[Apt.TELE];
            tele[0] = 0x7e;
            tele[1] = 0x7e;
            tele[2] = 0x7e;
            for (int k = 3; k < Apt.TELE; k++) tele[k] = (byte) ((seed >>> (k % 8)) & 0x0f);
            byte[] ta = new byte[W], tb = new byte[W];
            for (int c = 0; c < W; c++) {
                ta[c] = va[c] == Signal.MISSING ? 0 : va[c];
                tb[c] = vb[c] == Signal.MISSING ? 0 : vb[c];
            }
            var line = new Apt.Line(ta, tb, tele);
            var rnd = new SplittableRandom(seed + row * 0x9E37L);
            double amp = 0.35 + 0.65 * Math.clamp((snr + 6) / 24.0, 0, 1);
            var rx = Apt.demodulate(Apt.modulate(line, amp, snr, rnd), amp);
            ok[row] = rx != null;
            if (rx == null) {
                bad++;
            } else {
                for (int c = 0; c < W; c++) {
                    if (va[c] == Signal.MISSING) {
                        va[c] = Signal.MISSING;
                    } else {
                        va[c] = rx.a()[c];
                    }
                    vb[c] = vb[c] == Signal.MISSING ? Signal.MISSING : rx.b()[c];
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
            return new Product(id.toString(), sat, started, gaps, missing, vis, ir, mat, dropped.toString());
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

    static List<Card> cards(MinecraftServer server, UUID owner) {
        var p = gallery(server, owner);
        if (!Files.isDirectory(p)) return List.of();
        try (var list = Files.list(p)) {
            return list.filter(q -> q.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparingLong(Images::modified).reversed()).limit(LIMIT)
                    .map(Images::read).filter(Objects::nonNull)
                    .map(x -> new Card(x.id, x.sat, x.utc, x.missingRows, x.missingPixels)).toList();
        } catch (IOException e) {
            return List.of();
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
        return Map.of("id", p.id, "sat", p.sat, "utc", p.utc, "rows", p.missingRows, "pixels", p.missingPixels,
                "visible", enc.encodeToString(p.visible), "infrared", enc.encodeToString(p.infrared),
                "land", enc.encodeToString(p.land), "drops", p.dropped);
    }

    private Images() {}
}

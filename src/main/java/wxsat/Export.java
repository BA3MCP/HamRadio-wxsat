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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;

/**
 * 向外部工具导出站点位置与一张俯视底图。
 *
 * <p>输出到 {@code config/hamradio_wxsat/}：
 * <ul>
 *   <li>{@code panel-export.json}：所有 SDR 与地面站的位置、卫星、频率、状态</li>
 *   <li>{@code panel-map.png}：按导出范围采样的 256×256 俯视图，面板据此铺底</li>
 * </ul>
 *
 * <p>JSON 每 5 秒刷新一次；底图每 10 分钟重建一次，采样分摊到多个 tick，避免卡服。
 * 这里只读世界，不改任何方块和实体。
 */
public final class Export {
    private static final int PX = 256;
    private static final int STEP = 4096;       // 每 tick 采样多少像素
    private static final int JSON_TICKS = 100;  // 5 秒
    private static final int MAP_TICKS = 12_000;// 10 分钟
    private static final String[] SDR_UNITS = {"sdr_node", "sdr_dongle", "station_pc"};

    private static final Map<Long, WxEntity> LIVE = new ConcurrentHashMap<>();
    private static int jsonWait, mapWait;
    private static MapJob job;
    private static double[] mapBounds; // 最近一次底图对应的 x0,z0,x1,z1

    private Export() {}

    private record Station(ServerLevel level, BlockPos pos, WxEntity.Unit unit, String owner) {}

    private static final class MapJob {
        final ServerLevel level;
        final double x0, z0, x1, z1;
        final int[] rgb = new int[PX * PX];
        int cursor;

        MapJob(ServerLevel level, double x0, double z0, double x1, double z1) {
            this.level = level;
            this.x0 = x0;
            this.z0 = z0;
            this.x1 = x1;
            this.z1 = z1;
        }
    }

    static void tick(MinecraftServer server) {
        try {
            if (++jsonWait >= JSON_TICKS) {
                jsonWait = 0;
                write(server);
            }
            if (job == null && ++mapWait >= MAP_TICKS) {
                mapWait = 0;
                start(server);
            }
            if (job != null) {
                step();
            }
        } catch (Throwable t) {
            // 导出失败绝不能影响服务器
            job = null;
            mapWait = 0;
        }
    }

    private static Path dir() {
        return FabricLoader.getInstance().getConfigDir().resolve("hamradio-wxsat");
    }

    /** 方块实体每 tick 报一次到，这里只留主方块，零件不重复算。 */
    static void see(ServerLevel level, WxEntity e) {
        if (e == null || e.part()) return;
        if (LIVE.size() > 8192) LIVE.clear();
        LIVE.put(level.dimension().identifier().hashCode() * 31L + e.getBlockPos().asLong(), e);
    }

    /** 扫已报到的设备，挑出带 SDR 或地面站电脑的主方块。 */
    private static List<Station> scan(MinecraftServer server) {
        var out = new ArrayList<Station>();
        for (var it = LIVE.entrySet().iterator(); it.hasNext(); ) {
            var en = it.next();
            WxEntity e = en.getValue();
            if (e.isRemoved() || !(e.getLevel() instanceof ServerLevel level) || e.part()) {
                it.remove();
                continue;
            }
            for (var u : e.units) {
                if (u == null || !isSdr(u.id)) continue;
                String owner = "";
                if (e.owner != null) {
                    var p = server.getPlayerList().getPlayer(e.owner);
                    if (p != null) owner = p.getName().getString();
                }
                out.add(new Station(level, e.getBlockPos(), u, owner));
            }
        }
        return out;
    }

    private static boolean isSdr(String id) {
        for (var s : SDR_UNITS) {
            if (s.equals(id)) return true;
        }
        return false;
    }

    private static String satName(WxEntity.Unit u) {
        if (u.target <= 0) return "";
        var sat = Orbits.sat(u.target);
        return sat == null ? "" : sat.name();
    }

    private static String state(WxEntity.Unit u) {
        if (u.failed || !u.enabled) return "offline";
        if (u.status != null && (u.status.contains("录制") || u.status.contains("接收"))) return "streaming";
        if (!u.id.equals("station_pc")) return "idle";
        return "idle";
    }

    private static double[] bounds(List<Station> list) {
        double x0 = 0, z0 = 0, x1 = 0, z1 = 0;
        boolean any = false;
        for (var s : list) {
            double x = s.pos.getX() + 0.5, z = s.pos.getZ() + 0.5;
            if (!any) {
                x0 = x1 = x;
                z0 = z1 = z;
                any = true;
            } else {
                x0 = Math.min(x0, x);
                x1 = Math.max(x1, x);
                z0 = Math.min(z0, z);
                z1 = Math.max(z1, z);
            }
        }
        if (!any) {
            return new double[] {-128, -128, 128, 128};
        }
        double padX = Math.max(96, (x1 - x0) * 0.35);
        double padZ = Math.max(96, (z1 - z0) * 0.35);
        return new double[] {x0 - padX, z0 - padZ, x1 + padX, z1 + padZ};
    }

    private static boolean sameBounds(double[] a) {
        if (a == null || mapBounds == null) return false;
        for (int i = 0; i < 4; i++) {
            if (Math.abs(a[i] - mapBounds[i]) > 1.5) return false;
        }
        return true;
    }

    private static String num(double v) {
        return String.format(java.util.Locale.ROOT, "%.1f", v);
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** 写 JSON。底图存在且范围一致时带上 mapPng，否则面板按坐标网格画。 */
    private static void write(MinecraftServer server) {
        var list = scan(server);
        double[] b = bounds(list);
        StringBuilder sb = new StringBuilder(4096);
        sb.append("{\n");
        sb.append("  \"updated\": \"").append(java.time.Instant.now().toString()).append("\",\n");
        sb.append("  \"dimension\": \"")
                .append(esc(list.isEmpty() ? "minecraft:overworld" : list.get(0).level.dimension().identifier().toString()))
                .append("\",\n");
        String png = "";
        if (sameBounds(b) && Files.exists(dir().resolve("panel-map.png"))) {
            png = "panel-map.png";
        }
        sb.append("  \"mapPng\": \"").append(png).append("\",\n");
        sb.append("  \"bounds\": { \"x0\": ").append(num(b[0])).append(", \"z0\": ").append(num(b[1]))
                .append(", \"x1\": ").append(num(b[2])).append(", \"z1\": ").append(num(b[3])).append(" },\n");
        sb.append("  \"stations\": [\n");
        for (int i = 0; i < list.size(); i++) {
            var s = list.get(i);
            var u = s.unit;
            sb.append("    {");
            sb.append("\"id\": \"").append(esc(u.serial.toString())).append("\", ");
            sb.append("\"name\": \"").append(esc(u.model().zh())).append(" @").append(s.pos.getX()).append(",").append(s.pos.getZ()).append("\", ");
            sb.append("\"x\": ").append(num(s.pos.getX() + 0.5)).append(", ");
            sb.append("\"z\": ").append(num(s.pos.getZ() + 0.5)).append(", ");
            sb.append("\"y\": ").append(s.pos.getY()).append(", ");
            sb.append("\"dimension\": \"").append(esc(s.level.dimension().identifier().toString())).append("\", ");
            sb.append("\"satellite\": \"").append(esc(satName(u))).append("\", ");
            sb.append("\"freqHz\": ").append(u.hz).append(", ");
            sb.append("\"gain\": ").append(u.gain).append(", ");
            sb.append("\"state\": \"").append(state(u)).append("\", ");
            sb.append("\"player\": \"").append(esc(s.owner)).append("\"");
            sb.append("}");
            if (i + 1 < list.size()) sb.append(",");
            sb.append("\n");
        }
        sb.append("  ]\n}\n");
        try {
            Path d = dir();
            Files.createDirectories(d);
            Files.writeString(d.resolve("panel-export.json"), sb.toString(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            // 目录不可写就下次再试
        }
    }

    private static void start(MinecraftServer server) {
        var list = scan(server);
        if (list.isEmpty()) {
            mapWait = MAP_TICKS - 60; // 没有设备就晚点再试
            return;
        }
        ServerLevel level = list.get(0).level;
        double[] b = bounds(list);
        job = new MapJob(level, b[0], b[1], b[2], b[3]);
    }

    /** 每次 tick 采一小块，采完就写 PNG。 */
    private static void step() {
        var j = job;
        int end = Math.min(PX * PX, j.cursor + STEP);
        double spanX = j.x1 - j.x0, spanZ = j.z1 - j.z0;
        for (int i = j.cursor; i < end; i++) {
            int col = i % PX, row = i / PX;
            int bx = (int) Math.floor(j.x0 + (col + 0.5) * spanX / PX);
            int bz = (int) Math.floor(j.z0 + (row + 0.5) * spanZ / PX);
            var probe = new BlockPos(bx, j.level.getMinY(), bz);
            if (!j.level.hasChunkAt(probe)) {
                j.rgb[i] = 0x141414;
                continue;
            }
            int h = j.level.getHeight(Heightmap.Types.WORLD_SURFACE, bx, bz);
            var top = new BlockPos(bx, Math.max(j.level.getMinY(), h - 1), bz);
            BlockState st = j.level.getBlockState(top);
            int c = st.getMapColor(j.level, top).calculateARGBColor(MapColor.Brightness.NORMAL);
            j.rgb[i] = c & 0xFFFFFF;
        }
        j.cursor = end;
        if (j.cursor < PX * PX) return;

        try {
            var img = new BufferedImage(PX, PX, BufferedImage.TYPE_INT_RGB);
            img.setRGB(0, 0, PX, PX, j.rgb, 0, PX);
            Path d = dir();
            Files.createDirectories(d);
            Path tmp = d.resolve("panel-map.tmp.png");
            ImageIO.write(img, "png", tmp.toFile());
            Files.move(tmp, d.resolve("panel-map.png"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            mapBounds = new double[] {j.x0, j.z0, j.x1, j.z1};
            jsonWait = JSON_TICKS; // 底图换了，下一 tick 立刻重写 JSON
        } catch (Throwable ignored) {
            mapWait = MAP_TICKS - 1200;
        }
        job = null;
    }
}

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
import java.io.InputStream;

/**
 * 真实地球底图与云场。
 *
 * <p>陆地来自 Natural Earth 110m（公有领域）栅格化后的 8192×4096 掩膜，
 * 按等距圆柱投影存放，读入后压成 33.5 Mbit 的位图（4 MB 堆内存）。
 * 云场是按时间缓慢漂移的分形噪声，跟真实天气无关，只保证同一时刻、
 * 同一坐标在不同机器上算出同一个值。
 */
public final class Earth {
    private static final int W = 8192;
    private static final int H = 4096;
    private static volatile long[] bits;

    private Earth() {}

    private static void load() {
        if (bits != null) return;
        synchronized (Earth.class) {
            if (bits != null) return;
            long[] b = new long[W * H / 64];
            try (InputStream in = Earth.class.getResourceAsStream("/assets/hamradio_wxsat/earth_land.png")) {
                if (in != null) {
                    BufferedImage img = javax.imageio.ImageIO.read(in);
                    if (img != null) {
                        int iw = img.getWidth(), ih = img.getHeight();
                        var raster = img.getRaster();
                        for (int y = 0; y < H; y++) {
                            int sy = (int) ((long) y * ih / H);
                            for (int x = 0; x < W; x++) {
                                int sx = (int) ((long) x * iw / W);
                                if (raster.getSample(sx, sy, 0) == 0) continue;
                                int i = y * W + x;
                                b[i >> 6] |= 1L << (i & 63);
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
                // 底图缺失时按全海面处理，不影响主流程
            }
            bits = b;
        }
    }

    /** 该经纬度是否为陆地。 */
    public static boolean land(double lat, double lon) {
        load();
        int x = (int) Math.floor((lon + 180) / 360 * (W - 1));
        int y = (int) Math.floor((90 - lat) / 180 * (H - 1));
        if (x < 0) x += W;
        if (x >= W) x -= W;
        if (y < 0) y = 0;
        if (y >= H) y = H - 1;
        int i = y * W + x;
        return (bits[i >> 6] & (1L << (i & 63))) != 0;
    }

    /** 陆海掩膜是否已成功载入，供自检使用。 */
    public static boolean ready() {
        load();
        for (long b : bits) {
            if (b != 0) return true;
        }
        return false;
    }

    private static double hash(int x, int y, int seed) {
        int h = x * 374761393 + y * 668265263 + seed * 1442695041;
        h = (h ^ (h >> 13)) * 1274126177;
        return ((h ^ (h >> 16)) & 0xffffff) / 16777215.0;
    }

    private static double noise(double x, double y, int seed) {
        int xi = (int) Math.floor(x), yi = (int) Math.floor(y);
        double fx = x - xi, fy = y - yi;
        fx = fx * fx * (3 - 2 * fx);
        fy = fy * fy * (3 - 2 * fy);
        double a = hash(xi, yi, seed), b = hash(xi + 1, yi, seed);
        double c = hash(xi, yi + 1, seed), d = hash(xi + 1, yi + 1, seed);
        return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy;
    }

    private static double fbm(double x, double y) {
        double sum = 0, amp = 0.5, f = 1;
        for (int o = 0; o < 5; o++) {
            sum += noise(x * f, y * f, o * 71 + 13) * amp;
            amp *= 0.5;
            f *= 2.1;
        }
        return sum;
    }

    /**
     * 云量 0..1。按纬度带做了气候加权：赤道辐合带和多雨带云多，
     * 副热带高压带（撒哈拉、澳洲中部）云少。
     */
    public static double cloud(double lat, double lon, long utc) {
        double band = 0.55
                + 0.30 * Math.exp(-Math.pow((Math.abs(lat) - 3) / 11.0, 2))
                + 0.22 * Math.exp(-Math.pow((Math.abs(lat) - 55) / 14.0, 2))
                - 0.35 * Math.exp(-Math.pow((Math.abs(lat) - 26) / 9.0, 2));
        double sx = lon * 1.6 + utc / 6000.0;
        double sy = lat * 1.6;
        double v = fbm(sx, sy) * 0.85 + fbm(sx * 4, sy * 4) * 0.15;
        double d = (v - (1 - band)) * 4.2;
        return Math.clamp(d, 0, 1);
    }

    /** 地表反照率，可见光通道用。 */
    public static double albedo(double lat, double lon) {
        if (!land(lat, lon)) return 0.06;
        double dry = Math.exp(-Math.pow((Math.abs(lat) - 24) / 8.0, 2));
        double polar = Math.max(0, (Math.abs(lat) - 62) / 20.0);
        return Math.clamp(0.14 + 0.20 * dry + 0.55 * polar, 0.08, 0.85);
    }

    /** 地表温度 K，红外通道用。 */
    public static double surfaceK(double lat, double lon, long utc) {
        double base = 291 - Math.pow(Math.abs(lat) / 90.0, 1.6) * 62;
        if (!land(lat, lon)) base += 2;
        base += 6 * (Geo.sunUp(lat, lon, utc));
        return base;
    }
}

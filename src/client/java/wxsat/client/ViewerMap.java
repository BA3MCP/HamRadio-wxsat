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
package wxsat.client;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import wxsat.Earth;
import wxsat.Georef;
import wxsat.Images;
import wxsat.MapProjection;

/** SatDump-style viewer helpers: channel/composite rendering, tone adjustments, map overlay and projection canvas. */
final class ViewerMap {
    static final String[] CITY_NAMES = {
            "广州", "北京", "上海", "中国香港", "东京", "首尔", "马尼拉", "新加坡", "雅加达", "新德里", "孟买", "迪拜",
            "莫斯科", "伦敦", "巴黎", "柏林", "开罗", "拉各斯", "约翰内斯堡", "纽约", "洛杉矶", "墨西哥城", "圣保罗",
            "布宜诺斯艾利斯", "悉尼", "奥克兰", "温哥华", "雷克雅未克"};
    static final double[][] CITY_POS = {
            {23.13, 113.26}, {39.90, 116.41}, {31.23, 121.47}, {22.32, 114.17}, {35.68, 139.69}, {37.57, 126.98},
            {14.60, 120.98}, {1.35, 103.82}, {-6.21, 106.85}, {28.61, 77.21}, {19.08, 72.88}, {25.20, 55.27},
            {55.76, 37.62}, {51.51, -0.13}, {48.86, 2.35}, {52.52, 13.40}, {30.04, 31.24}, {6.52, 3.38},
            {-26.20, 28.05}, {40.71, -74.01}, {34.05, -118.24}, {19.43, -99.13}, {-23.55, -46.63},
            {-34.60, -58.38}, {-33.87, 151.21}, {-36.85, 174.76}, {49.28, -123.12}, {64.15, -21.94}};

    static final String[] MODES = {"灰阶 A 通道", "伪彩", "红外增强", "红外灰阶 B", "RGB 合成", "海温 SST", "植被 NDVI"};

    record Adjust(boolean equalize, boolean invert, double brightness, double contrast, double gamma) {
        static final Adjust DEFAULT = new Adjust(false, false, 0.0, 1.0, 1.0);
    }

    private ViewerMap() {}

    static int[] render(Images.Product img, int mode, Adjust adj) {
        int w = img.width(), h = img.height(), n = w * h;
        int[] rgb = new int[n];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) rgb[y * w + x] = img.pixel(mode, x, y) & 0xFFFFFF;
        if (adj == null) adj = Adjust.DEFAULT;
        if (adj.equalize()) {
            int[] hist = new int[256];
            for (int c : rgb) {
                int lum = (int) (0.299 * ((c >> 16) & 255) + 0.587 * ((c >> 8) & 255) + 0.114 * (c & 255));
                hist[Math.clamp(lum, 0, 255)]++;
            }
            double[] cdf = new double[256];
            double acc = 0, first = 0;
            for (int i = 0; i < 256; i++) { acc += hist[i]; cdf[i] = acc; if (first == 0 && hist[i] > 0) first = cdf[i]; }
            double span = Math.max(1, acc - first);
            int[] lut = new int[256];
            for (int i = 0; i < 256; i++) lut[i] = (int) Math.clamp(Math.round((cdf[i] - first) / span * 255.0), 0, 255);
            for (int i = 0; i < n; i++) {
                int c = rgb[i];
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                int lum = Math.clamp((int) Math.round(0.299 * r + 0.587 * g + 0.114 * b), 0, 255);
                double f = lum == 0 ? 0 : lut[lum] / (double) lum;
                rgb[i] = (clamp(r * f) << 16) | (clamp(g * f) << 8) | clamp(b * f);
            }
        }
        if (adj.invert() || adj.brightness() != 0 || adj.contrast() != 1.0 || adj.gamma() != 1.0) {
            int[] tr = new int[256];
            for (int v = 0; v < 256; v++) {
                double x = (v + adj.brightness() * 110.0 - 128.0) * adj.contrast() + 128.0;
                x = Math.clamp(x, 0, 255);
                if (adj.gamma() != 1.0) x = 255.0 * Math.pow(x / 255.0, adj.gamma());
                if (adj.invert()) x = 255.0 - x;
                tr[v] = (int) Math.clamp(Math.round(x), 0, 255);
            }
            for (int i = 0; i < n; i++) {
                int c = rgb[i];
                rgb[i] = (tr[(c >> 16) & 255] << 16) | (tr[(c >> 8) & 255] << 8) | tr[c & 255];
            }
        }
        return rgb;
    }

    private static int clamp(double v) { return (int) Math.clamp(Math.round(v), 0, 255); }

    /** Sparse overlay layer (ARGB, 0 = transparent): coastline and graticule in image pixel space. */
    static int[] overlay(int w, int h, Georef geo, boolean coast, boolean grid) {
        int[] out = new int[w * h];
        if (geo == null || !geo.valid()) return out;
        double[] b = geo.bounds();
        double latSpan = b[1] - b[0], lonSpan = b[3] - b[2];
        if (grid) {
            double step = Math.max(latSpan, lonSpan) > 40 ? 10 : Math.max(latSpan, lonSpan) > 12 ? 5 : 2;
            for (double lat = Math.ceil(b[0] / step) * step; lat <= b[1]; lat += step) {
                for (double lon = b[2]; lon <= b[3]; lon += Math.max(0.1, lonSpan / 260)) mark(out, w, h, geo, lat, lon, 0x9E1E93A8);
            }
            for (double lon = Math.ceil(b[2] / step) * step; lon <= b[3]; lon += step) {
                for (double lat = b[0]; lat <= b[1]; lat += Math.max(0.1, latSpan / 220)) mark(out, w, h, geo, lat, lon, 0x9E1E93A8);
            }
        }
        if (coast) {
            double step = Math.max(0.12, Math.max(latSpan, lonSpan) / 170);
            for (double lat = b[0]; lat < b[1]; lat += step) {
                for (double lon = b[2]; lon < b[3]; lon += step) {
                    boolean l0 = Earth.land(lat, lon);
                    if (l0 != Earth.land(lat + step, lon) || l0 != Earth.land(lat, lon + step)) {
                        mark(out, w, h, geo, lat, lon, 0xB8C6F29B);
                    }
                }
            }
        }
        return out;
    }

    private static void mark(int[] out, int w, int h, Georef geo, double lat, double lon, int color) {
        double[] uv = geo.uv(lat, lon);
        if (uv == null) return;
        int x = (int) Math.clamp(Math.round(uv[0] * (w - 1)), 0, w - 1);
        int y = (int) Math.clamp(Math.round(uv[1] * (h - 1)), 0, h - 1);
        out[y * w + x] = color;
    }

    /** Screen position of a city inside the swath, as {u,v} normalized or null. */
    static double[] cityUv(Georef geo, int i) {
        if (geo == null || !geo.valid()) return null;
        return geo.uv(CITY_POS[i][0], CITY_POS[i][1]);
    }

    /** Renders the swath onto a map projection canvas (RGB array of cw*ch). */
    static int[] project(Images.Product img, int[] adjusted, Georef geo, MapProjection.Kind kind, int cw, int ch,
                         boolean baseMap, boolean layerImage, int blendPct, boolean grid, boolean coast) {
        if (geo == null || !geo.valid()) return null;
        MapProjection.View view = MapProjection.view(kind, geo.bounds());
        int iw = img.width(), ih = img.height();
        int[] out = new int[cw * ch];
        byte[] landMask = baseMap || coast ? new byte[cw * ch] : null;
        for (int py = 0; py < ch; py++) {
            for (int px = 0; px < cw; px++) {
                double u = (px + 0.5) / cw, v = (py + 0.5) / ch;
                double[] ll = view.unproject(u, v);
                if (ll == null) {
                    out[py * cw + px] = 0x05090E;
                    if (landMask != null) landMask[py * cw + px] = 2;
                    continue;
                }
                boolean land = Earth.land(ll[0], ll[1]);
                if (landMask != null) landMask[py * cw + px] = (byte) (land ? 1 : 0);
                int color = baseMap ? baseColor(ll[0], land) : 0x0B1016;
                if (layerImage) {
                    double[] uv = geo.uv(ll[0], ll[1]);
                    if (uv != null) {
                        int sx = (int) Math.clamp(Math.round(uv[0] * (iw - 1)), 0, iw - 1);
                        int sy = (int) Math.clamp(Math.round(uv[1] * (ih - 1)), 0, ih - 1);
                        int p = adjusted[sy * iw + sx];
                        double f = Math.clamp(blendPct / 100.0, 0, 1);
                        int r = (int) (((p >> 16) & 255) * f + ((color >> 16) & 255) * (1 - f));
                        int g = (int) (((p >> 8) & 255) * f + ((color >> 8) & 255) * (1 - f));
                        int b = (int) ((p & 255) * f + (color & 255) * (1 - f));
                        color = (Math.clamp(r, 0, 255) << 16) | (Math.clamp(g, 0, 255) << 8) | Math.clamp(b, 0, 255);
                    }
                }
                out[py * cw + px] = color;
            }
        }
        if (coast && landMask != null) {
            for (int py = 0; py < ch; py++) {
                for (int px = 0; px < cw; px++) {
                    int i = py * cw + px;
                    byte l = landMask[i];
                    if (l == 2) continue;
                    byte r = px + 1 < cw ? landMask[i + 1] : l;
                    byte d = py + 1 < ch ? landMask[i + cw] : l;
                    if (l != r || l != d) out[i] = 0x9BE28B;
                }
            }
        }
        if (grid) {
            double[] b = geo.bounds();
            double span = Math.max(b[1] - b[0], b[3] - b[2]);
            double step = span > 60 ? 15 : span > 20 ? 10 : 5;
            for (double lat = -80; lat <= 80; lat += step) {
                for (double lon = b[2] - 10; lon <= b[3] + 10; lon += Math.max(0.2, (b[3] - b[2] + 20) / 240)) {
                    plot(out, cw, ch, view.project(lat, lon), 0x1E93A8);
                }
            }
            for (double lon = -180; lon < 180; lon += step) {
                for (double lat = b[0] - 10; lat <= b[1] + 10; lat += Math.max(0.2, (b[1] - b[0] + 20) / 240)) {
                    plot(out, cw, ch, view.project(lat, lon), 0x1E93A8);
                }
            }
        }
        // City markers on projected maps (labels are drawn by the screen where applicable).
        if (grid) {
            for (double[] cp : CITY_POS) {
                double[] uv = view.project(cp[0], cp[1]);
                if (uv == null) continue;
                int x = (int) Math.round(uv[0] * (cw - 1)), y = (int) Math.round(uv[1] * (ch - 1));
                if (x < 1 || x >= cw - 1 || y < 1 || y >= ch - 1) continue;
                out[y * cw + x] = 0xFFF7FBFF;
                out[y * cw + x + 1] = 0xFFF7FBFF;
                out[(y + 1) * cw + x] = 0xFFF7FBFF;
                out[(y + 1) * cw + x + 1] = 0xFFF7FBFF;
            }
        }
        return out;
    }

    private static void plot(int[] out, int cw, int ch, double[] uv, int rgb) {
        if (uv == null) return;
        int x = (int) Math.round(uv[0] * (cw - 1)), y = (int) Math.round(uv[1] * (ch - 1));
        if (x < 0 || x >= cw || y < 0 || y >= ch) return;
        int old = out[y * cw + x];
        out[y * cw + x] = ((old >> 16 & 255) / 2 + (rgb >> 16 & 255) / 2) << 16
                | ((old >> 8 & 255) / 2 + (rgb >> 8 & 255) / 2) << 8 | ((old & 255) / 2 + (rgb & 255) / 2);
    }

    private static int baseColor(double lat, boolean land) {
        if (Math.abs(lat) > 72) return land ? 0xC7D6E2 : 0x9FB9CE;
        if (land) {
            if (Math.abs(lat) < 28) return 0x3E6B47;
            return Math.abs(lat) < 55 ? 0x4D6B4A : 0x56685A;
        }
        return Math.abs(lat) < 30 ? 0x123B5E : 0x143250;
    }

    /** Writes an RGB array as PNG with optional annotation header; returns true on success. */
    static boolean savePng(Path file, int w, int h, int[] rgb, String annotation) {
        try {
            if (file.getParent() != null) Files.createDirectories(file.getParent());
            BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) bi.setRGB(x, y, rgb[y * w + x] & 0xFFFFFF);
            if (annotation != null && !annotation.isEmpty()) {
                var g2 = bi.createGraphics();
                // Top bar: dark translucent strip with white text
                g2.setColor(new java.awt.Color(0, 0, 0, 160));
                g2.fillRect(0, 0, w, 13);
                g2.setColor(java.awt.Color.WHITE);
                g2.setFont(new java.awt.Font("Monospaced", java.awt.Font.PLAIN, 10));
                String clipped = annotation.length() > w / 6 ? annotation.substring(0, w / 6) : annotation;
                g2.drawString(clipped, 2, 10);
                // Bottom-right: mode label
                g2.setColor(new java.awt.Color(0, 0, 0, 140));
                g2.fillRect(w - 72, h - 12, 72, 12);
                g2.setColor(java.awt.Color.LIGHT_GRAY);
                g2.drawString("wxsat PNG", w - 68, h - 3);
                g2.dispose();
            }
            return ImageIO.write(bi, "PNG", file.toFile());
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Legacy 4-arg overload without annotation. */
    static boolean savePng(Path file, int w, int h, int[] rgb) { return savePng(file, w, h, rgb, null); }
}

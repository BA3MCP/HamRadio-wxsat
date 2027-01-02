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
import java.util.ArrayList;
import java.util.List;

/**
 * 真实地球陆海底图、多层云物理模型与地表温度。
 *
 * <p>陆地来自 Natural Earth 110m（公有领域）栅格化后的 8192×4096 掩膜，
 * 按等距圆柱投影存放，读入后压成 33.5 Mbit 的位图（4 MB 堆内存）。
 * 云场用域扭曲分形噪声模拟锋面/气旋、ITCZ、副热带高压与对流单体，分出低云/层云、
 * 薄卷云和积雨云塔三种光学与高度特性，并支持传入地面雨雪/雷暴强度做局部对流增强。
 * 同一时刻、同一坐标与天气输入在不同机器上算出完全相同的值。
 */
public final class Earth {
    private static final int W = 8192;
    private static final int H = 4096;
    private static volatile long[] bits;

    /** Cloud layer summary: geometric cover 0..1, extinction optical depth, cloud albedo, mean layer temperature drop below ground (K). */
    public record CloudModel(double cover, double optical, double visAlbedo, double tempDropK,
                             double lowCover, double cirrusCover, double towerCover) {}

    private Earth() {}

    private static void load() {
        if (bits != null) return;
        synchronized (Earth.class) {
            if (bits != null) return;
            long[] b = new long[W * H / 64];
            try (InputStream in = Earth.class.getResourceAsStream("/assets/hamradio_wxsat/textures/earth_land.png")) {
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

    /** Deterministic tropical cyclone: active over a 5-day lifecycle with westward drift and poleward beta drift. */
    public record Cyclone(double lat, double lon, double radiusKm, double eyeKm, double intensity) {}

    private static final int CYC_CACHE_MIN = 10;
    private static volatile List<Cyclone> cycloneCache = List.of();
    private static volatile long cycloneCacheKey = Long.MIN_VALUE;

    /** Returns 0–4 active cyclones at the given UTC second (deterministic, cached per 10-minute bucket). */
    public static List<Cyclone> cyclones(long utc) {
        long key = utc / (CYC_CACHE_MIN * 60L);
        if (key == cycloneCacheKey) return cycloneCache;
        var out = new ArrayList<Cyclone>();
        long today = Math.floorDiv(utc, 86400L);
        for (long d = today - 5; d <= today; d++) {
            int h = (int) (d * 2654435761L) ^ 0x5EED00;
            h ^= h >>> 16;
            h *= 0x45D9F3B;
            h ^= h >>> 13;
            if ((h & 3) != 0) continue; // 25% spawn chance per day
            double lat0 = 8.0 + ((h >> 4) & 15) * 1.1;       // 8–24.5°
            double lon0 = ((h >> 8) & 255) * 1.42 - 120.0;    // -120° to 242° (wraps)
            if (lon0 > 180) lon0 -= 360;
            double cat = 1.0 + ((h >> 16) & 7) * 0.5;         // 1.0–4.5 intensity scale
            if (cat > 4.0) cat = 4.0;
            double age = (utc - d * 86400L) / 86400.0;
            if (age < 0 || age > 5.0) continue;
            // Intensity curve: ramp up 1d, peak 2d, decay 2d
            double inten;
            if (age < 1.0) inten = cat * age;
            else if (age < 3.0) inten = cat;
            else inten = cat * Math.max(0, (5.0 - age) / 2.0);
            if (inten < 0.5) continue;
            // Track: westward 4°/day, poleward 0.4°/day
            double lon = lon0 - age * 4.0;
            double lat = lat0 + age * 0.4;
            double radiusKm = 150 + cat * 120; // 270–630 km
            double eyeKm = inten >= 2.5 ? 12 + cat * 8 : 0; // eye only for strong systems
            out.add(new Cyclone(Math.clamp(lat, -50, 50), Math.IEEEremainder(lon, 360), radiusKm, eyeKm, Math.clamp(inten / 4.0, 0, 1)));
        }
        // Sort by intensity descending so stronger cyclones dominate
        out.sort((a, b) -> Double.compare(b.intensity, a.intensity));
        if (out.size() > 4) out = new ArrayList<>(out.subList(0, 4));
        cycloneCacheKey = key;
        cycloneCache = List.copyOf(out);
        return cycloneCache;
    }

    /** Cyclone cloud fraction at (lat,lon) for a given cyclone; 0 = clear, 1 = full overcast. */
    private static double cycloneCloud(double lat, double lon, Cyclone c) {
        double dKm = Geo.groundMetres(lat, lon, c.lat(), c.lon()) / 1000.0;
        if (dKm > c.radiusKm()) return 0;
        double bearing = Geo.bearing(c.lat(), c.lon(), lat, lon);
        double rNorm = dKm / c.radiusKm();
        double eyeNorm = c.eyeKm() / c.radiusKm();
        // Clear eye
        if (eyeNorm > 0 && rNorm < eyeNorm * 0.6) return 0;
        // Spiral modulation (2 arms rotating with time)
        double phase = Math.toRadians(bearing) * 2 + rNorm * 9.0;
        double spiral = 0.45 + 0.55 * (0.5 + 0.5 * Math.sin(phase));
        // Radial profile: peak at eyewall, decaying outward
        double peak = eyeNorm > 0 ? eyeNorm : 0.12;
        double radial = Math.exp(-Math.pow((rNorm - peak) / 0.28, 2));
        double result = radial * spiral * c.intensity();
        return Math.clamp(result, 0, 1);
    }

    private static double hash(int x, int y, int seed) {
        int h = x * 374761393 + y * 668265263 + seed * 1442695041;
        h = (h ^ (h >> 13)) * 1274126177;
        return ((h ^ (h >> 16)) & 0xffffff) / 16777215.0;
    }

    private static double noise(double x, double y, int seed) {
        if (!Double.isFinite(x) || !Double.isFinite(y)) return 0.5;
        int xi = (int) Math.floor(x), yi = (int) Math.floor(y);
        double fx = x - xi, fy = y - yi;
        fx = fx * fx * (3 - 2 * fx);
        fy = fy * fy * (3 - 2 * fy);
        double a = hash(xi, yi, seed), b = hash(xi + 1, yi, seed);
        double c = hash(xi, yi + 1, seed), d = hash(xi + 1, yi + 1, seed);
        return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy;
    }

    /**
     * Band-limited fbm with 3 octaves (f = 1, 2, 4): highest octave keeps cloud features >= ~12 km across,
     * well above the 3-4 km pixel footprint so sub-pixel clouds blend as cover instead of aliasing into salt-and-pepper noise.
     */
    private static double fbm(double x, double y, int salt) {
        double sum = 0, amp = 0.5714, f = 1; // normalized weights 4/7, 2/7, 1/7 -> mean 0.5, range 0..1
        for (int o = 0; o < 3; o++) {
            sum += noise(x * f, y * f, salt + o * 71 + 13) * amp;
            amp *= 0.5;
            f *= 2.0;
        }
        return sum;
    }

    private static double smoothstep(double e0, double e1, double x) {
        double t = Math.clamp((x - e0) / (e1 - e0), 0, 1);
        return t * t * (3 - 2 * t);
    }

    /** Effective geometric cloud cover 0..1 (fractional cloud amount, not optical thickness). */
    public static double cloud(double lat, double lon, long utc) {
        return cloudModel(lat, lon, utc, 0, 0).cover();
    }

    public static CloudModel cloudModel(double lat, double lon, long utc) {
        return cloudModel(lat, lon, utc, 0, 0);
    }

    /**
     * Multi-layer cloud physics:
     * <ul>
     *   <li>Domain-warped fbm bends frontal bands into cyclonic eddies; wind drift direction flips with latitude (trade winds west, westerlies east).</li>
     *   <li>Low/frontal deck: optical depth ~3.4 per unit cover, albedo ~0.62, tops ~10-14 K below ground.</li>
     *   <li>Thin cirrus veil: broad and shifted slightly east of fronts, optical depth only ~0.3 per unit cover (translucent in visible, high/cold in IR).</li>
     *   <li>Convective cumulonimbus towers: sparse small cells, optical depth ~8.5 (opaque, bright white), tops ~85 K below ground (colder with thunderstorms).</li>
     * </ul>
     */
    public static CloudModel cloudModel(double lat, double lon, long utc, double rainBoost, double thunderBoost) {
        if (!Double.isFinite(lat) || !Double.isFinite(lon)) return new CloudModel(0, 0, 0.6, 0, 0, 0, 0);
        lat = Math.clamp(lat, -90, 90);
        lon = Math.IEEEremainder(lon, 360.0);
        double rb = Double.isFinite(rainBoost) ? Math.clamp(rainBoost, 0, 2) : 0;
        double tb = Double.isFinite(thunderBoost) ? Math.clamp(thunderBoost, 0, 2) : 0;
        if (tb > 0.1) rb = Math.max(rb, 0.9 + 0.4 * tb);

        // Tropical cyclone: compute max cloud contribution once, used for both rain/thunder boost and cloud overlay
        double cycMax = 0;
        for (var tc : cyclones(utc)) {
            double cc = cycloneCloud(lat, lon, tc);
            if (cc > cycMax) cycMax = cc;
        }
        if (cycMax > 0) { rb = Math.max(rb, cycMax * 1.8); tb = Math.max(tb, cycMax * 0.9); }

        double absLat = Math.abs(lat);
        double windDir = Math.clamp((absLat - 23.0) / 12.0, -1.0, 1.0);
        // Bounded advection: uniform eastward drift for continuity plus bounded sinusoidal wind-band phase offset.
        // Never multiply a latitude-dependent velocity by raw UNIX epoch seconds (that shears the field into sub-pixel stripes).
        double drift = utc / 14_400.0;
        double shear = 4.0 * windDir * Math.sin(utc / 9_000.0);
        double u = lon * 0.9 + drift + shear;
        double v = lat * 0.9;

        double wx = (fbm(u * 0.5, v * 0.5, 11) - 0.5) * 1.7;
        double wy = (fbm(u * 0.5 + 41.3, v * 0.5 - 27.8, 12) - 0.5) * 1.7;
        double wu = u + wx, wv = v + wy;

        double decl = Geo.solarDeclinationDeg(utc);
        double itczLat = 4.5 + decl * 0.20;
        double it = Math.exp(-Math.pow((lat - itczLat) / 9.0, 2));
        double storm = Math.exp(-Math.pow((absLat - 55) / 12.0, 2));
        double subtrop = Math.exp(-Math.pow((absLat - 25) / 8.0, 2));
        double bandActivity = Math.clamp(0.18 + 0.55 * it + 0.50 * storm - 0.45 * subtrop + 0.55 * rb, 0.04, 1.25);

        // Low / stratiform / frontal deck: crisp elongated frontal cloud bands warped into cyclonic curves, with clear-sky gaps.
        double frontField = 0.35 * fbm(wu * 1.05, wv * 1.05, 21) + 0.65 * noise(wu * 0.65 + 0.55 * wv, wv * 2.9, 22);
        double loThresh = 0.62 - 0.22 * bandActivity;
        double lowCover = smoothstep(loThresh, loThresh + 0.28, frontField);
        double stratDeck = !land(lat, lon)
                ? smoothstep(0.46, 0.78, fbm(u * 1.8, v * 1.8, 33)) * 0.40 * Math.exp(-Math.pow((absLat - 22) / 9.0, 2))
                : 0;
        lowCover = Math.clamp(Math.max(lowCover, stratDeck) + 0.12 * rb * fbm(u * 1.4, v * 1.4, 34) - 0.10 * subtrop, 0, 1);

        // High thin cirrus shield (slightly shifted downwind/east of fronts).
        double cirField = fbm(wu * 0.62 - 0.38, wv * 0.62 + 1.7, 44);
        double cirrusCover = smoothstep(0.50, 0.86, cirField) * Math.clamp(0.10 + 0.85 * bandActivity - 0.1 * subtrop, 0, 1) * 0.85;

        // Convective towers: wide smooth response relative to per-pixel gradient so cover never toggles 0<->1 between pixels.
        double cbField = fbm(u * 2.2 + wx * 1.6, v * 2.2 + wy * 1.6, 55);
        double cbThresh = 0.62 - 0.06 * it - 0.04 * storm - 0.14 * rb;
        double towerCover = smoothstep(cbThresh, cbThresh + 0.32, cbField) * Math.clamp(1.1 - 1.05 * subtrop + 0.5 * rb, 0, 1);

        // Overlay tropical cyclone cloud on top of the base field
        if (cycMax > 0) {
            lowCover = Math.max(lowCover, cycMax * 0.95);
            towerCover = Math.max(towerCover, cycMax * 0.80);
            cirrusCover = Math.max(cirrusCover, cycMax * 0.50);
        }

        double oLow = 3.4 * lowCover, oCir = 0.32 * cirrusCover, oTow = 8.5 * towerCover;
        double optical = oLow + oCir + oTow;
        double cover = Math.clamp(1 - (1 - lowCover) * (1 - 0.75 * cirrusCover) * (1 - 0.95 * towerCover), 0, 1);
        double visAlbedo = optical > 1e-6 ? (0.62 * oLow + 0.26 * oCir + 0.90 * oTow) / optical : 0.6;

        double dLow = 10.5 + 3.0 * Math.sin(Math.toRadians(absLat));
        double dCir = 60.0 + 8.0 * it;
        double dTow = 84.0 + 12.0 * Math.min(1, it) + 14.0 * Math.min(tb, 1.5);
        double tempDropK = optical > 1e-6 ? (dLow * oLow + dCir * oCir + dTow * oTow) / optical : 0;
        return new CloudModel(cover, optical, visAlbedo, tempDropK, lowCover, cirrusCover, towerCover);
    }

    /** 地表反照率（无云晴空）：海洋约 0.06，沙漠约 0.34，极地冰雪可达 0.7。 */
    public static double albedo(double lat, double lon) {
        if (!Double.isFinite(lat) || !Double.isFinite(lon)) return 0.15;
        if (!land(lat, lon)) return 0.06;
        double dry = Math.exp(-Math.pow((Math.abs(lat) - 24) / 8.0, 2));
        double polar = Math.clamp((Math.abs(lat) - 60) / 20.0, 0, 1);
        return Math.clamp(0.15 + 0.20 * dry + 0.55 * polar, 0.08, 0.78);
    }

    /**
     * 地表温度（K）：随纬度、半球季节（南半球反相、海洋热惯性削弱季节振幅）、地方太阳时昼夜温差
     * （下午 14:30 前后最热、凌晨最冷，陆地温差大海洋小）变化。
     */
    public static double surfaceK(double lat, double lon, long utc) {
        if (!Double.isFinite(lat) || !Double.isFinite(lon)) return 288.0;
        lat = Math.clamp(lat, -90, 90);
        lon = Math.IEEEremainder(lon, 360.0);
        boolean isLand = land(lat, lon);
        double absLat = Math.abs(lat);
        double base = 298 - 62 * Math.pow(absLat / 90.0, 1.55);
        double days = utc / 86_400.0;
        // cos peaks at day-of-year ~186 (early July NH land maximum after ~2-week lag behind June solstice).
        double doy = ((days % 365.24) + 365.24) % 365.24;
        double seasonPhase = 2 * Math.PI * (doy - 186.0) / 365.24;
        double hemi = lat >= 0 ? 1.0 : -1.0;
        double seaFactor = isLand ? 1.0 : 0.35;
        double seasonAmp = (3.0 + 15.0 * Math.sin(Math.toRadians(absLat))) * seaFactor;
        double season = Math.cos(seasonPhase) * hemi * seasonAmp;

        double hour = ((utc / 3600.0) + lon / 15.0) % 24.0;
        if (hour < 0) hour += 24.0;
        double diurnalWave = Math.cos(2 * Math.PI * (hour - 14.5) / 24.0);
        double diurnalAmp = (isLand ? 6.5 : 1.3) * (0.35 + 0.65 * Math.cos(Math.toRadians(absLat)));
        return Math.clamp(base + season + diurnalWave * diurnalAmp, 185, 325);
    }

    /** Ground reflectance combining block material, luminance and climate albedo. */
    static double sceneAlbedo(int mat, double lum, double lat, double lon) {
        return switch (mat) {
            case 1 -> 0.06;                                       // water
            case 2 -> 0.78;                                       // snow
            case 6 -> 0.55;                                       // ice
            case 3 -> 0.10;                                       // lava
            case 4 -> 0.12 + 0.08 * Math.clamp(lum / 255.0, 0, 1); // vegetation
            case 5 -> 0.36;                                       // sand
            default -> 0.5 * albedo(lat, lon) + 0.5 * Math.clamp(lum / 255.0 * 0.5, 0, 0.5);
        };
    }

    /**
     * Pure radiative-transfer pixel model. Returns packed {@code (vis << 16) | (ir << 8) | cloudByte},
     * with each byte in 0..252 (never colliding with the 255 missing marker).
     */
    static int sampleScene(double lat, double lon, int sy, int seaLevel, int mat, double lum,
                           double rainBoost, double thunderBoost, long utcSec) {
        Earth.CloudModel cm = cloudModel(lat, lon, utcSec, rainBoost, thunderBoost);
        double groundRefl = sceneAlbedo(mat, lum, lat, lon);
        double transV = Math.exp(-cm.optical());
        double refl = groundRefl * transV + cm.visAlbedo() * (1 - transV);
        double sun = Geo.sunUp(lat, lon, utcSec);
        int vis = (int) Math.round(Math.clamp(Math.pow(Math.clamp(refl, 0, 1), 0.85) * 250.0 * (0.05 + 0.95 * sun), 0, 250));

        double groundK = surfaceK(lat, lon, utcSec) - Math.max(0, sy - seaLevel) * 0.0065;
        if (mat == 3) groundK = Math.max(groundK, 620);
        double emiss = 1 - Math.exp(-cm.optical() * 0.85);
        double drop = Math.min(cm.tempDropK(), Math.max(0, groundK - 184));
        double sceneK = groundK - drop * emiss;
        if (mat == 3) sceneK = Math.max(sceneK, 600);
        int ir = (int) Math.round(Math.clamp((305.0 - sceneK) / 113.0 * 205.0 + 35.0, 0, 252));

        double alphaVis = (1 - transV) * (0.45 + 0.61 * cm.visAlbedo());
        int cld = (int) Math.round(Math.clamp(alphaVis, 0, 1) * 254);
        return (vis << 16) | (ir << 8) | cld;
    }
}

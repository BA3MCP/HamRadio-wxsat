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

/** Pure satellite image pixel renderer (no Minecraft classes, offline-testable). */
public final class Render {
    /** Special land/material byte marking a digital segment/codeword loss (not an unloaded chunk). */
    public static final int DIGITAL_LOSS_MAT = 7;

    private Render() {}

    private static int hash(int x, int y, int salt) {
        int h = x * 374761393 + y * 668265263 + salt * 1442695041;
        h = (h ^ (h >> 13)) * 1274126177;
        return (h ^ (h >> 16)) & 0x7fffffff;
    }

    private static int rgb(int r, int g, int b) {
        return (Math.clamp(r, 0, 255) << 16) | (Math.clamp(g, 0, 255) << 8) | Math.clamp(b, 0, 255);
    }

    private static int mix(int c1, int c2, double t) {
        t = Math.clamp(t, 0, 1);
        int r1 = (c1 >> 16) & 255, g1 = (c1 >> 8) & 255, b1 = c1 & 255;
        int r2 = (c2 >> 16) & 255, g2 = (c2 >> 8) & 255, b2 = c2 & 255;
        return rgb((int) Math.round(r1 + (r2 - r1) * t), (int) Math.round(g1 + (g2 - g1) * t), (int) Math.round(b1 + (b2 - b1) * t));
    }

    /**
     * Renders one pixel of a composite strip.
     *
     * @param mode         0 grayscale channel A, 1 false colour (cloud-white overlay by day, IR enhancement at night), 2 IR thermal palette
     * @param frameBars    APT sync bars (real 39-bit Sync A / Sync B patterns) on both sides of the video plus an AVHRR telemetry wedge strip on the far right
     */
    public static int pixel(int mode, int v, int ir, int mat, int cloud, boolean night, boolean droppedLine,
                            int x, int y, int width, int height, boolean frameBars, long utc) {
        if (droppedLine) {
            // APT sync-loss line: black bar with faint analog static streaks (no magenta).
            int n = hash(x, y, 17) % 19;
            int g = 8 + n + (hash(x, y, 19) % 11 == 0 ? 18 : 0);
            return rgb(g, g, g + 2);
        }

        if (frameBars) {
            int syncW = Math.max(2, (int) Math.round(width * 0.028));
            int teleW = Math.max(3, (int) Math.round(width * 0.024));
            if (x < syncW) {
                // Sync A: real 39-bit pattern (7 cycles of 1040 Hz bars) scaled into the left strip.
                int bit = (int) Math.min(Apt.SYNC - 1, (long) x * Apt.SYNC / syncW);
                int bar = Apt.syncBit(false, bit) ? 234 : 22;
                int jitter = (hash(x, y, 23) % 5) - 2;
                return rgb(bar + jitter, bar + jitter, bar + jitter);
            }
            if (x >= width - syncW - teleW && x < width - teleW) {
                // Sync B: real 39-bit pattern (7 cycles of 832 Hz bars) before the telemetry strip.
                int rel = x - (width - syncW - teleW);
                int bit = (int) Math.min(Apt.SYNC - 1, (long) rel * Apt.SYNC / syncW);
                int bar = Apt.syncBit(true, bit) ? 234 : 22;
                int jitter = (hash(x, y, 29) % 5) - 2;
                return rgb(bar + jitter, bar + jitter, bar + jitter);
            }
            if (x >= width - teleW) {
                // Telemetry B wedge: AVHRR ch4 grey table, one step every 8 lines, 128-line cycle.
                int level = Apt.telemetryLevel(true, "4", y);
                return rgb(level, level, level);
            }
        }

        // Missing pixels: digital segment loss = dark noisy flecks; unloaded ground = dark slate (no purple).
        if (v == 255 || ir == 255) {
            if (mat == DIGITAL_LOSS_MAT) {
                int r = 16 + hash(x, y, 31) % 38, g = 16 + hash(x, y, 37) % 38, b = 16 + hash(x, y, 41) % 38;
                return rgb(r, g, b);
            }
            int s = 22 + hash(x, y, 43) % 11;
            return rgb(s, s + 4, s + 8);
        }

        if (mode == 0) {
            return rgb(v, v, v);
        }
        if (mode == 3) {
            // Channel B infrared grayscale.
            return rgb(ir, ir, ir);
        }
        if (mode == 4) {
            // RGB composite: visible drives red/green, infrared drives blue (warm surfaces, cool cloud tops).
            return rgb(v, (v + ir) / 2, ir);
        }
        if (mode == 2) {
            // IR thermal enhancement anchored to actual ir byte distribution (ir ~40-65 warm ground/sea, ~110-150 mid cloud, ~200-245 cold tops).
            double t = ir / 255.0;
            int[][] stops = {{16, 32, 110}, {20, 124, 186}, {42, 182, 120}, {232, 212, 62}, {242, 112, 42}, {202, 42, 92}, {154, 72, 212}, {252, 248, 255}};
            double[] pos = {0.12, 0.22, 0.32, 0.44, 0.58, 0.72, 0.86, 0.96};
            if (t <= pos[0]) return rgb(stops[0][0], stops[0][1], stops[0][2]);
            for (int i = 0; i < pos.length - 1; i++) {
                if (t <= pos[i + 1]) {
                    double k = (t - pos[i]) / (pos[i + 1] - pos[i]);
                    int[] a = stops[i], b = stops[i + 1];
                    return rgb((int) Math.round(a[0] + (b[0] - a[0]) * k), (int) Math.round(a[1] + (b[1] - a[1]) * k), (int) Math.round(a[2] + (b[2] - a[2]) * k));
                }
            }
            return rgb(255, 252, 232);
        }

        // mode == 1: false colour.
        int micro = (hash(x, y, 47) % 7) - 3;
        if (night) {
            // Nighttime APT carries IR on both channels: WXtoImg-style IR temperature enhancement.
            double t = Math.clamp((ir - 30) / 210.0, 0, 1);
            int base = t < 0.45
                    ? mix(mat == 1 ? 0x14263E : 0x202C36, 0x7D8F9E, t / 0.45)
                    : mix(0x7D8F9E, 0xF4F8FF, (t - 0.45) / 0.55);
            return rgb(((base >> 16) & 255) + micro, ((base >> 8) & 255) + micro, (base & 255) + micro);
        }

        // Daytime: ground colour from surface class, overlaid with translucent-to-opaque white cloud layer.
        int ground = switch (mat) {
            case 1 -> 0x184888;                                  // water: deep blue
            case 2 -> 0xE2ECF8;                                  // snow
            case 6 -> 0xB4DCF0;                                  // ice
            case 3 -> 0xDC4619;                                  // lava
            case 4 -> 0x3E8C38;                                  // vegetation
            case 5 -> 0xC8AA6E;                                  // sand / desert
            default -> 0x82786C;                                 // bare rock / soil / urban
        };
        ground = mix(ground, 0x101820, Math.max(0, 0.22 - v / 1200.0));
        double alpha = Math.clamp(cloud / 254.0, 0, 1);
        // Thickest and coldest convective tops become pure bright white; thinner cloud is a soft white veil.
        int cloudWhite = ir >= 215 && cloud >= 225 ? 0xFFFFFF : 0xF5F8FC;
        int c = mix(ground, cloudWhite, alpha);
        return rgb(((c >> 16) & 255) + micro, ((c >> 8) & 255) + micro, (c & 255) + micro);
    }
}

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

/**
 * 地图投影正反算（纯逻辑，可在离线测试中验证）：
 * 等经纬（EQUIRECT）、墨卡托（MERCATOR）、极射赤面（STEREO，按条带所在半球取北极/南极）、
 * 静止轨道盘面（TPERS，以条带中心经度为中心的球面正交视角近似）。
 * 画布归一化坐标 u∈[0,1] 左→右、v∈[0,1] 上→下。
 */
public final class MapProjection {
    public enum Kind { EQUIRECT, MERCATOR, STEREO, TPERS }

    public static Kind kind(String s) {
        if (s == null) return Kind.EQUIRECT;
        return switch (s.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "MERCATOR" -> Kind.MERCATOR;
            case "STEREO" -> Kind.STEREO;
            case "TPERS" -> Kind.TPERS;
            default -> Kind.EQUIRECT;
        };
    }

    public static final class View {
        private final Kind kind;
        private final double[] bounds;
        private final double lon0, pole, minX, maxX, minY, maxY;

        private View(Kind kind, double[] bounds) {
            this.kind = kind;
            this.bounds = bounds.clone();
            double minLat = bounds[0], maxLat = bounds[1], minLon = bounds[2], maxLon = bounds[3];
            double cLat = (minLat + maxLat) / 2, cLon = (minLon + maxLon) / 2;
            this.lon0 = cLon;
            this.pole = cLat >= 0 ? 1 : -1;
            double padLat = Math.max(0.5, (maxLat - minLat) * 0.08), padLon = Math.max(0.5, (maxLon - minLon) * 0.08);
            double x0, x1, y0, y1;
            switch (kind) {
                case EQUIRECT -> { x0 = minLon - padLon; x1 = maxLon + padLon; y0 = minLat - padLat; y1 = maxLat + padLat; }
                case MERCATOR -> {
                    x0 = minLon - padLon; x1 = maxLon + padLon;
                    y0 = merc(Math.clamp(minLat - padLat, -85, 85)); y1 = merc(Math.clamp(maxLat + padLat, -85, 85));
                }
                case STEREO, TPERS -> {
                    double sx0 = Double.POSITIVE_INFINITY, sx1 = Double.NEGATIVE_INFINITY, sy0 = Double.POSITIVE_INFINITY, sy1 = Double.NEGATIVE_INFINITY;
                    for (int i = 0; i <= 16; i++) {
                        double t = i / 16.0;
                        double[][] pts = {
                                {minLat + t * (maxLat - minLat), minLon}, {minLat + t * (maxLat - minLat), maxLon},
                                {minLat, minLon + t * (maxLon - minLon)}, {maxLat, minLon + t * (maxLon - minLon)}};
                        for (double[] pt : pts) {
                            double[] xy = kind == Kind.STEREO ? stereoPlane(pt[0], pt[1]) : orthoPlane(pt[0], pt[1]);
                            if (xy == null) continue;
                            sx0 = Math.min(sx0, xy[0]); sx1 = Math.max(sx1, xy[0]);
                            sy0 = Math.min(sy0, xy[1]); sy1 = Math.max(sy1, xy[1]);
                        }
                    }
                    if (!Double.isFinite(sx0)) { sx0 = -1; sx1 = 1; sy0 = -1; sy1 = 1; }
                    double px = Math.max(0.05, (sx1 - sx0) * 0.08), py = Math.max(0.05, (sy1 - sy0) * 0.08);
                    x0 = sx0 - px; x1 = sx1 + px; y0 = sy0 - py; y1 = sy1 + py;
                }
                default -> { throw new IllegalStateException(); }
            }
            if (x1 - x0 < 1e-6) x1 = x0 + 1e-3;
            if (y1 - y0 < 1e-6) y1 = y0 + 1e-3;
            this.minX = x0; this.maxX = x1; this.minY = y0; this.maxY = y1;
        }

        public Kind kind() { return kind; }
        public double[] bounds() { return bounds.clone(); }

        private double[] stereoPlane(double lat, double lon) {
            double latP = pole * lat;
            if (latP <= -89.0) return null;
            double dlon = Math.toRadians(arc(lon - lon0));
            double rho = Math.tan(Math.PI / 4 - Math.toRadians(latP) / 2);
            return new double[] {rho * Math.sin(dlon), rho * Math.cos(dlon)};
        }

        private double[] orthoPlane(double lat, double lon) {
            double latR = Math.toRadians(lat), dlon = Math.toRadians(arc(lon - lon0));
            double z = Math.cos(latR) * Math.cos(dlon);
            if (z < -0.05) return null;
            return new double[] {Math.cos(latR) * Math.sin(dlon), Math.sin(latR)};
        }

        /** Forward mapping (lat,lon) → normalized canvas {u,v}; null when outside projection domain. */
        public double[] project(double lat, double lon) {
            double x, y;
            switch (kind) {
                case EQUIRECT -> { x = lon; y = lat; }
                case MERCATOR -> { x = lon; y = merc(Math.clamp(lat, -85, 85)); }
                case STEREO -> {
                    double[] p = stereoPlane(lat, lon);
                    if (p == null) return null;
                    x = p[0]; y = p[1];
                }
                case TPERS -> {
                    double[] p = orthoPlane(lat, lon);
                    if (p == null) return null;
                    x = p[0]; y = p[1];
                }
                default -> { return null; }
            }
            double u = (x - minX) / (maxX - minX);
            double v = kind == Kind.EQUIRECT || kind == Kind.MERCATOR || kind == Kind.TPERS
                    ? (maxY - y) / (maxY - minY) : (y - minY) / (maxY - minY);
            if (u < -0.5 || u > 1.5 || v < -0.5 || v > 1.5) return null;
            return new double[] {u, v};
        }

        /** Inverse mapping normalized canvas (u,v) → {lat,lon}; null if outside projection domain. */
        public double[] unproject(double u, double v) {
            double x = minX + u * (maxX - minX);
            double y = kind == Kind.EQUIRECT || kind == Kind.MERCATOR || kind == Kind.TPERS
                    ? maxY - v * (maxY - minY) : minY + v * (maxY - minY);
            double lat, lon;
            switch (kind) {
                case EQUIRECT -> { lat = y; lon = x; }
                case MERCATOR -> { lat = invMerc(y); lon = x; }
                case STEREO -> {
                    double rho = Math.hypot(x, y);
                    double latP = Math.toDegrees(Math.PI / 2 - 2 * Math.atan(rho));
                    lat = pole * latP;
                    lon = lon0 + Math.toDegrees(Math.atan2(x, y));
                }
                case TPERS -> {
                    double r = Math.hypot(x, y);
                    if (r > 1.0) return null;
                    lat = Math.toDegrees(Math.asin(Math.clamp(y, -1, 1)));
                    lon = lon0 + Math.toDegrees(Math.atan2(x, Math.sqrt(Math.max(0, 1 - r * r))));
                }
                default -> { return null; }
            }
            if (lat < -90 || lat > 90 || !Double.isFinite(lat) || !Double.isFinite(lon)) return null;
            lon = wrap(lon);
            return new double[] {lat, lon};
        }
    }

    public static View view(Kind kind, double[] bounds) { return new View(kind, bounds); }

    private static double arc(double d) {
        d %= 360.0;
        if (d > 180) d -= 360;
        if (d < -180) d += 360;
        return d;
    }

    private static double wrap(double lon) {
        lon = (lon + 180.0) % 360.0;
        if (lon < 0) lon += 360.0;
        return lon - 180.0;
    }

    private static double merc(double latDeg) {
        double r = Math.toRadians(Math.clamp(latDeg, -85, 85));
        return Math.log(Math.tan(Math.PI / 4 + r / 2));
    }

    private static double invMerc(double y) {
        return Math.toDegrees(2 * Math.atan(Math.exp(y)) - Math.PI / 2);
    }

    private MapProjection() {}
}

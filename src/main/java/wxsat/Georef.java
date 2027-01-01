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
 * 四角地理参考（西北/东北/西南/东南，纬度/经度）。用于把扫描条带图像映射到真实经纬度：
 * 支持双线性正算（u,v → lat,lon）与牛顿迭代反算（lat,lon → u,v），并处理跨日期变更线的经度环绕。
 */
public record Georef(double nwLat, double nwLon, double neLat, double neLon,
                     double swLat, double swLon, double seLat, double seLon) {
    public boolean valid() {
        if (!(Double.isFinite(nwLat) && Double.isFinite(nwLon) && Double.isFinite(neLat) && Double.isFinite(neLon)
                && Double.isFinite(swLat) && Double.isFinite(swLon) && Double.isFinite(seLat) && Double.isFinite(seLon))) return false;
        if (Math.abs(nwLat) > 90 || Math.abs(neLat) > 90 || Math.abs(swLat) > 90 || Math.abs(seLat) > 90) return false;
        double latSpan = Math.max(Math.abs(nwLat - swLat), Math.abs(neLat - seLat));
        double lonSpan = Math.max(arc(swLon - nwLon), arc(seLon - neLon));
        return latSpan > 1e-4 || lonSpan > 1e-4;
    }

    /** Shortest signed angular difference wrapped to [-180,180]. */
    private static double arc(double d) {
        d %= 360.0;
        if (d > 180) d -= 360;
        if (d < -180) d += 360;
        return d;
    }

    private static double unwrap(double lon, double ref) { return ref + arc(lon - ref); }

    private double uNe() { return unwrap(neLon, nwLon); }
    private double uSw() { return unwrap(swLon, nwLon); }
    private double uSe() { return unwrap(seLon, uSw()); }

    /** Normalizes longitude into [-180,180). */
    private static double norm(double lon) {
        lon = (lon + 180.0) % 360.0;
        if (lon < 0) lon += 360.0;
        return lon - 180.0;
    }

    /** Forward bilinear mapping: u (0=west,1=east), v (0=north,1=south) → {lat, lon}. */
    public double[] latLon(double u, double v) {
        u = Math.clamp(u, 0.0, 1.0);
        v = Math.clamp(v, 0.0, 1.0);
        double ne = uNe(), sw = uSw(), se = uSe();
        double topLat = nwLat + (neLat - nwLat) * u, topLon = nwLon + (ne - nwLon) * u;
        double botLat = swLat + (seLat - swLat) * u, botLon = sw + (se - sw) * u;
        double lat = topLat + (botLat - topLat) * v;
        double lon = topLon + (botLon - topLon) * v;
        return new double[] {lat, norm(lon)};
    }

    /**
     * Inverse mapping by Newton iteration. Returns {u,v} if the point falls inside (with small tolerance),
     * otherwise null. Unwraps the query longitude relative to the swath centre.
     */
    public double[] uv(double lat, double lon) {
        double ne = uNe(), sw = uSw(), se = uSe();
        double centerLon = nwLon + ((ne - nwLon) + (se - sw)) * 0.25;
        double targetLon = unwrap(lon, centerLon);
        // Corner vectors in (lat, lon) space.
        double p00x = nwLat, p00y = nwLon;
        double d10x = neLat - nwLat, d10y = ne - nwLon;          // along u at v=0
        double d01x = swLat - nwLat, d01y = sw - nwLon;          // along v at u=0
        double d11x = seLat - swLat - d10x, d11y = se - sw - d10y; // cross term
        double u = 0.5, v = 0.5;
        for (int it = 0; it < 8; it++) {
            double fx = p00x + d10x * u + d01x * v + d11x * u * v - lat;
            double fy = p00y + d10y * u + d01y * v + d11y * u * v - targetLon;
            if (Math.abs(fx) < 1e-9 && Math.abs(fy) < 1e-9) break;
            double j00 = d10x + d11x * v, j01 = d01x + d11x * u;
            double j10 = d10y + d11y * v, j11 = d01y + d11y * u;
            double det = j00 * j11 - j01 * j10;
            if (Math.abs(det) < 1e-14) return null;
            double du = (fx * j11 - fy * j01) / det;
            double dv = (fy * j00 - fx * j10) / det;
            u -= du;
            v -= dv;
            if (u < -2 || u > 3 || v < -2 || v > 3) return null;
        }
        if (u < -0.02 || u > 1.02 || v < -0.02 || v > 1.02) return null;
        return new double[] {Math.clamp(u, 0.0, 1.0), Math.clamp(v, 0.0, 1.0)};
    }

    /** Center {lat, lon}. */
    public double[] center() {
        double ne = uNe(), sw = uSw(), se = uSe();
        double lat = (nwLat + neLat + swLat + seLat) * 0.25;
        double lon = norm((nwLon + ne + sw + se) * 0.25);
        return new double[] {lat, lon};
    }

    /** Bounding box {minLat, maxLat, minLonUnwrapped, maxLonUnwrapped} (longitudes continuous around center). */
    public double[] bounds() {
        double ne = uNe(), sw = uSw(), se = uSe();
        double minLat = Math.min(Math.min(nwLat, neLat), Math.min(swLat, seLat));
        double maxLat = Math.max(Math.max(nwLat, neLat), Math.max(swLat, seLat));
        double[] lons = {nwLon, ne, sw, se};
        double minLon = Math.min(Math.min(lons[0], lons[1]), Math.min(lons[2], lons[3]));
        double maxLon = Math.max(Math.max(lons[0], lons[1]), Math.max(lons[2], lons[3]));
        return new double[] {minLat, maxLat, minLon, maxLon};
    }
}

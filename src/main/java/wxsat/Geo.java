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
 * 世界坐标与真实经纬度的换算（气象卫星附属默认观测原点为广州 23.1291°N / 113.2644°E）。
 *
 * <p>遵循 Minecraft 坐标习惯：+x 向东（经度增大）、+z 向南（纬度减小）。1 格 = 1 米。
 * 原点可在 {@code realism.properties} 用 {@code origin_lat}/{@code origin_lon} 覆盖；默认独立使用广州，
 * 不跟随也不修改母模组 HamRadio 的观测点。
 */
public final class Geo {
    /** 气象卫星默认观测点：广州（纬度 °N、经度 °E、海拔 km）。 */
    public static final double DEFAULT_LAT = 23.1291;
    public static final double DEFAULT_LON = 113.2644;
    public static final double DEFAULT_ALT_KM = 0.011;

    public static double ORIGIN_LAT = DEFAULT_LAT;
    public static double ORIGIN_LON = DEFAULT_LON;
    public static final double EARTH_RADIUS_M = 6_371_000.0;
    /** 每度纬度的平均球面子午线弧长（米）。 */
    public static final double METRE_PER_DEG = Math.PI * EARTH_RADIUS_M / 180.0;
    public static final double METRE_PER_BLOCK = 1.0;
    public static final double APT_KM_PER_PIXEL = 4.0;
    /** HRIT regional sector ground sampling interval (3 km, not curvature-warped). */
    public static final double HRIT_KM_PER_PIXEL = 3.0;

    /** Solar declination in degrees for a UTC epoch second. */
    public static double solarDeclinationDeg(long utc) {
        double days = utc / 86_400.0;
        return 23.44 * Math.sin(2 * Math.PI * (days % 365.24 - 80.0) / 365.24);
    }

    /** Great-circle surface distance in metres between two lat/lon points. */
    public static double groundMetres(double lat1, double lon1, double lat2, double lon2) {
        double a1 = Math.toRadians(lat1), a2 = Math.toRadians(lat2);
        double da = a2 - a1, dl = Math.toRadians(lon2 - lon1);
        double h = Math.sin(da / 2) * Math.sin(da / 2) + Math.cos(a1) * Math.cos(a2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(Math.max(0, h))));
    }

    public static synchronized void setOrigin(double lat, double lon) {
        if (Double.isFinite(lat) && Double.isFinite(lon)) {
            ORIGIN_LAT = Math.clamp(lat, -85.0, 85.0);
            ORIGIN_LON = Math.IEEEremainder(lon, 360.0);
        }
    }

    public static double latOf(double z) { return ORIGIN_LAT - z * METRE_PER_BLOCK / METRE_PER_DEG; }
    public static double lonOf(double x) { return ORIGIN_LON + x * METRE_PER_BLOCK / (METRE_PER_DEG * Math.cos(Math.toRadians(ORIGIN_LAT))); }
    public static double zOf(double lat) { return (ORIGIN_LAT - lat) * METRE_PER_DEG / METRE_PER_BLOCK; }
    public static double xOf(double lon) { return (lon - ORIGIN_LON) * METRE_PER_DEG * Math.cos(Math.toRadians(ORIGIN_LAT)) / METRE_PER_BLOCK; }

    /** Spherical great-circle destination given local north/east metre offsets. Returns {lat, lon} in degrees. */
    public static double[] offset(double lat, double lon, double north, double east) {
        double d = Math.hypot(north, east) / EARTH_RADIUS_M;
        if (d < 1e-12) return new double[] {lat, lon};
        double brg = Math.atan2(east, north), a = Math.toRadians(lat);
        double sinLat = Math.sin(a) * Math.cos(d) + Math.cos(a) * Math.sin(d) * Math.cos(brg);
        double lat2 = Math.asin(Math.clamp(sinLat, -1, 1));
        double lon2 = Math.toRadians(lon) + Math.atan2(Math.sin(brg) * Math.sin(d) * Math.cos(a), Math.cos(d) - Math.sin(a) * Math.sin(lat2));
        double lonDeg = Math.toDegrees(lon2);
        if (lonDeg > 180) lonDeg -= 360;
        if (lonDeg < -180) lonDeg += 360;
        return new double[] {Math.toDegrees(lat2), lonDeg};
    }

    /** Initial great-circle bearing in degrees clockwise from north (0..360). */
    public static double bearing(double lat1, double lon1, double lat2, double lon2) {
        double a = Math.toRadians(lat1), b = Math.toRadians(lat2), dl = Math.toRadians(lon2 - lon1);
        double y = Math.sin(dl) * Math.cos(b), x = Math.cos(a) * Math.sin(b) - Math.sin(a) * Math.cos(b) * Math.cos(dl);
        double deg = Math.toDegrees(Math.atan2(y, x));
        return (deg % 360 + 360) % 360;
    }

    /** 太阳直射点，返回 {lat, lon}。用于昼夜分界和可见光通道。 */
    public static double[] subsolar(long utc) {
        double days = utc / 86_400.0;
        double frac = days - Math.floor(days);
        double decl = Math.toRadians(solarDeclinationDeg(utc));
        double lon = -360.0 * (frac - 0.5);
        if (lon < -180) lon += 360;
        if (lon > 180) lon -= 360;
        return new double[] {decl * 180 / Math.PI, lon};
    }

    /** 某点此刻的太阳高度余弦，0 为地平线以下。 */
    public static double sunUp(double lat, double lon, long utc) {
        double[] s = subsolar(utc);
        double d = Math.toRadians(lat), sd = Math.toRadians(s[0]);
        double h = Math.toRadians(lon - s[1]);
        double cosZ = Math.sin(d) * Math.sin(sd) + Math.cos(d) * Math.cos(sd) * Math.cos(h);
        return Math.max(0, cosZ);
    }

    private Geo() {}
}

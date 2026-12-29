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
 * 世界坐标与真实经纬度的换算。
 *
 * <p>世界原点 (0,0) 就是北京，天安门一带取 39.90°N / 116.41°E；1 格 = 1 米，
 * +x 向东、+z 向南（Minecraft 原生方向）。所以 (0,-1000) 是北京往南 1 km，
 * (1000,0) 是往东 1 km。这个换算同时用于观测点定位和卫星足迹。
 */
public final class Geo {
    public static final double ORIGIN_LAT = 39.90;
    public static final double ORIGIN_LON = 116.41;
    /** 每度纬度对应的米数，地球平均子午线弧长。 */
    public static final double METRE_PER_DEG = 111_320.0;
    /** 1 格 = 1 米。 */
    public static final double METRE_PER_BLOCK = 1.0;
    /** 高分辨率气象卫星的星下点像素间距，APT / LRPT 都是 4 km。 */
    public static final double APT_KM_PER_PIXEL = 4.0;
    /** 静止轨道 HRIT 全盘图约 16 km 一格。 */
    public static final double HRIT_KM_PER_PIXEL = 16.0;

    public static double latOf(double z) {
        return ORIGIN_LAT + z * METRE_PER_BLOCK / METRE_PER_DEG;
    }

    public static double lonOf(double x) {
        return ORIGIN_LON + x * METRE_PER_BLOCK / (METRE_PER_DEG * Math.cos(Math.toRadians(ORIGIN_LAT)));
    }

    public static double zOf(double lat) {
        return (lat - ORIGIN_LAT) * METRE_PER_DEG / METRE_PER_BLOCK;
    }

    public static double xOf(double lon) {
        return (lon - ORIGIN_LON) * METRE_PER_DEG * Math.cos(Math.toRadians(ORIGIN_LAT)) / METRE_PER_BLOCK;
    }

    /** 从参考点按「北向、东向」米数偏移，返回 {lat, lon}。 */
    public static double[] offset(double lat, double lon, double north, double east) {
        double nlat = lat + north / METRE_PER_DEG;
        double nlon = lon + east / (METRE_PER_DEG * Math.cos(Math.toRadians(lat)));
        if (nlon > 180) nlon -= 360;
        if (nlon < -180) nlon += 360;
        return new double[] {Math.clamp(nlat, -89.9, 89.9), nlon};
    }

    /** 太阳直射点，返回 {lat, lon}。用于昼夜分界和可见光通道。 */
    public static double[] subsolar(long utc) {
        double days = utc / 86_400.0;
        double frac = days - Math.floor(days);
        double decl = 23.44 * Math.sin(2 * Math.PI * (days % 365.24 - 80.0) / 365.24) * Math.PI / 180;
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

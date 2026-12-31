package wxsat;

import java.io.Reader;
import java.nio.file.*;
import java.util.Properties;

/** Runtime realism and pacing options in config/hamradio-wxsat/realism.properties. */
public final class WxConfig {
    public static volatile int lineIntervalTicks = 10;
    public static volatile boolean realisticSchedule = false;
    public static volatile int geoScanSeconds = 180;
    public static volatile double rotatorMinEl = 3.0;
    public static volatile double rotatorSpeedDegS = 14.0;
    public static volatile boolean windJitter = true;
    public static volatile int preAosSeconds = 30;
    public static volatile int acquireGraceSeconds = 150;
    /** Scan lines per recording (default 360 lines = 180 s at 0.5 s/line). */
    public static volatile int passLines = 360;
    /** 0 = never auto-delete gallery images; >0 = cap stored images per player. */
    public static volatile int galleryKeep = 0;
    private static volatile boolean loaded;

    public static synchronized void load() {
        try {
            Path dir = FabricLoaderAccess.configDir().resolve("hamradio-wxsat");
            Files.createDirectories(dir);
            Path file = dir.resolve("realism.properties");
            if (!Files.exists(file)) {
                Files.writeString(file, """
                    # 每行成像间隔（游戏 tick，20 tick = 1 秒）。默认 10 tick = 0.5 秒/行，与 NOAA APT 行速一致。
                    line_interval_ticks=10
                    # 每次录制的扫描行数（120-720，默认 360 行；默认行速下约 180 秒、星下点移动约 1300 km 的长条带）。
                    pass_lines=360
                    # 个人图库每人最多保留多少张（默认 0 = 永久保留不删旧图，翻页可看全部历史；设正整数则超出后自动清理最旧图片）。
                    gallery_keep=0
                    # 真实卫星发射机停播时段模拟（开启后部分时段卫星发射机关闭，提示停播而非天线故障）。默认关闭。
                    realistic_schedule=false
                    # 静止轨道（HRIT）一整幅局部扇区扫描周期（秒），图像按扫描进度逐条出现。默认 180 秒。
                    geo_scan_seconds=180
                    # 云台自动跟踪的最低仰角（度），低于该仰角悬停等待而不硬追地平线。
                    rotator_min_el=3.0
                    # 云台最大转动角速度（度/秒）。
                    rotator_speed_deg_s=14.0
                    # 雨雪大风天气下的云台指向风致抖动。
                    wind_jitter=true
                    # 预约过境提前多少秒开始检查电源与信号链路（预热捕获，0-50 秒，信号锁定后才正式计行）。
                    pre_aos_seconds=30
                    # 预约在升起后多少秒内持续捕获信号（遮挡地平线或低仰角晚出信号宽限，30-300 秒）。
                    acquire_grace_seconds=150
                    # 气象卫星默认观测点经纬度（仅本附属使用，不跟随也不影响母模组 HamRadio 的观测点）。默认广州 23.1291°N, 113.2644°E。
                    # 两项需成对有效填写，任一项缺失/非法/超范围时回退默认广州。
                    origin_lat=23.1291
                    origin_lon=113.2644
                    """);
            }
            Properties p = new Properties();
            try (Reader r = Files.newBufferedReader(file)) { p.load(r); }
            lineIntervalTicks = parseInt(p.getProperty("line_interval_ticks"), 10, 1, 100);
            realisticSchedule = Boolean.parseBoolean(p.getProperty("realistic_schedule", "false").trim());
            geoScanSeconds = parseInt(p.getProperty("geo_scan_seconds"), 180, 20, 1800);
            rotatorMinEl = parseDouble(p.getProperty("rotator_min_el"), 3.0, 0.0, 30.0);
            rotatorSpeedDegS = parseDouble(p.getProperty("rotator_speed_deg_s"), 14.0, 2.0, 120.0);
            windJitter = Boolean.parseBoolean(p.getProperty("wind_jitter", "true").trim());
            preAosSeconds = parseInt(p.getProperty("pre_aos_seconds"), 30, 0, 50);
            acquireGraceSeconds = parseInt(p.getProperty("acquire_grace_seconds"), 150, 30, 300);
            passLines = parseInt(p.getProperty("pass_lines"), 360, 120, 720);
            galleryKeep = parseInt(p.getProperty("gallery_keep"), 0, 0, 100_000);
            double[] origin = parseOrigin(p.getProperty("origin_lat", ""), p.getProperty("origin_lon", ""));
            Orbits.setSite(origin[0], origin[1], Geo.DEFAULT_ALT_KM);
        } catch (Exception e) {
            System.err.println("[HamRadio-wxsat] realism.properties 读取失败，沿用默认：" + e.getMessage());
        }
        loaded = true;
    }

    public static void ensure() { if (!loaded) load(); }
    public static double rowSeconds() { return lineIntervalTicks / 20.0; }

    /** Pure origin parser: paired valid lat (-85..85) & lon -> custom; otherwise wxsat Guangzhou default (never parent HMR). */
    static double[] parseOrigin(String latS, String lonS) {
        try {
            String a = latS == null ? "" : latS.trim(), b = lonS == null ? "" : lonS.trim();
            if (a.isEmpty() || b.isEmpty()) return new double[]{Geo.DEFAULT_LAT, Geo.DEFAULT_LON};
            double la = Double.parseDouble(a), lo = Double.parseDouble(b);
            if (!Double.isFinite(la) || !Double.isFinite(lo) || Math.abs(la) > 85.0) return new double[]{Geo.DEFAULT_LAT, Geo.DEFAULT_LON};
            return new double[]{la, Math.IEEEremainder(lo, 360.0)};
        } catch (Exception e) {
            return new double[]{Geo.DEFAULT_LAT, Geo.DEFAULT_LON};
        }
    }

    private static int parseInt(String s, int def, int min, int max) {
        try { return Math.clamp(Integer.parseInt(s.trim()), min, max); } catch (Exception e) { return def; }
    }
    private static double parseDouble(String s, double def, double min, double max) {
        try { return Math.clamp(Double.parseDouble(s.trim()), min, max); } catch (Exception e) { return def; }
    }

    private static final class FabricLoaderAccess {
        static Path configDir() { return net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir(); }
    }
    private WxConfig() {}
}

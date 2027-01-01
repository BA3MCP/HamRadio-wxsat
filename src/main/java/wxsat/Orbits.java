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

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import radio.orbit.Orbit;

/**
 * 卫星目录与星历。
 *
 * <p>目录收录 42 颗现役/备用气象卫星（极轨 APT/LRPT/AHRPT 与静止轨道 HRIT），带运营方、任务状态与下行说明。
 * 其中 137 MHz APT（3 颗）与 LRPT（3 颗）有完整解调链，其余做数字链跟踪、成像与过境预报。
 * 每个接收设备/玩家按自身世界坐标计算观测点，不再共享一个会被他人覆盖的全局观测点。
 *
 * <p>星历默认联网更新：向 CelesTrak 拉取 TLE 并落盘到 {@code config/hamradio-wxsat/orbits/<id>.tle}，断网用本地缓存；
 * weather 组缺失的卫星按 NORAD 编号单独补取。开关与刷新间隔在 {@code config/hamradio-wxsat/orbit.properties}。
 */
public final class Orbits {
    public record Sat(int id,String name,long hz,int width,String mode,String polar,double threshold,boolean geo,boolean demo,double eirp,String status,String operator,String note){
        public boolean operational(){return "现役".equals(status);}
        public boolean backup(){return status!=null&&(status.startsWith("备用")||status.startsWith("在轨测试"));}
    }
    public record Look(double az,double el,double km,double doppler,long epoch){}

    /**
     * 极化说明（按公开广播规格核对）：
     * APT / LRPT 均为 RHCP；GOES HRIT（1694.1 MHz）为线极化（垂直偏置，NOAA OSPO 官方规格）；
     * Himawari HRIT、Fengyun-4A/B L 波段（FY-4B 已升级为左右旋圆极化，取 RHCP）、GK-2A HRIT（1695.40 MHz）与 Elektro-L HRIT 为 RHCP；
     * MSG（Meteosat-9/10/11，1695.15 MHz）按 WMO OSCAR 数据库为线极化（linear），保留 LINEAR。
     */
    public static final List<Sat> CATALOG=List.of(
        // 137 MHz APT（NOAA POES）
        new Sat(25338,"NOAA-15",137_620_000,38_000,"APT","RHCP",6,false,false,46,"现役","NOAA","137 MHz · APT · 2400 Hz 副载波 · 双通道模拟扫描"),
        new Sat(28654,"NOAA-18",137_912_500,38_000,"APT","RHCP",6,false,false,46,"现役","NOAA","137 MHz · APT · 2400 Hz 副载波 · 双通道模拟扫描"),
        new Sat(33591,"NOAA-19",137_100_000,38_000,"APT","RHCP",6,false,false,46,"现役","NOAA","137 MHz · APT · 2400 Hz 副载波 · 双通道模拟扫描"),
        // 137 MHz LRPT：OQPSK 72 ksym/s（射频带宽约 150 kHz）
        new Sat(44387,"Meteor-M2 2",137_100_000,150_000,"LRPT","RHCP",4,false,false,50,"现役","Roscosmos","137 MHz · LRPT · OQPSK 72 ksym/s · CCSDS RS(255,223)"),
        new Sat(57166,"Meteor-M2 3",137_900_000,150_000,"LRPT","RHCP",4,false,false,50,"现役","Roscosmos","137 MHz · LRPT · OQPSK 72 ksym/s · CCSDS RS(255,223)"),
        new Sat(59051,"Meteor-M2 4",137_100_000,150_000,"LRPT","RHCP",4,false,false,50,"现役","Roscosmos","137 MHz · LRPT · OQPSK 72 ksym/s · CCSDS RS(255,223)"),
        // 1.7 GHz / X 波段 AHRPT（极轨高码率 CCSDS 下行）
        new Sat(38771,"Metop-B",1_701_300_000,4_000_000,"AHRPT","LINEAR",6,false,false,66,"现役","EUMETSAT","L 波段 1.7 GHz · AHRPT · CCSDS 4 MHz"),
        new Sat(43689,"Metop-C",1_701_300_000,4_000_000,"AHRPT","LINEAR",6,false,false,66,"现役","EUMETSAT","L 波段 1.7 GHz · AHRPT · CCSDS 4 MHz"),
        new Sat(65159,"Metop-SG A1",1_701_300_000,4_000_000,"AHRPT","LINEAR",6,false,false,66,"在轨测试","EUMETSAT","L 波段 1.7 GHz · AHRPT · METimage 多光谱成像"),
        new Sat(43013,"NOAA-20 (JPSS-1)",1_707_000_000,4_000_000,"AHRPT","LINEAR",6,false,false,66,"现役","NOAA","L 波段 1.7 GHz · AHRPT · VIIRS 多光谱扫描"),
        new Sat(54234,"NOAA-21 (JPSS-2)",1_707_000_000,4_000_000,"AHRPT","LINEAR",6,false,false,66,"现役","NOAA","L 波段 1.7 GHz · AHRPT · VIIRS 多光谱扫描"),
        new Sat(43010,"Fengyun-3D",1_704_500_000,4_000_000,"AHRPT","LINEAR",6,false,false,66,"现役","CMA","L 波段 1.7 GHz · AHRPT · MERSI-II 多光谱成像"),
        new Sat(49008,"Fengyun-3E",1_704_500_000,4_000_000,"AHRPT","LINEAR",6,false,false,66,"现役","CMA","L 波段 1.7 GHz · AHRPT · 晨昏轨道 MERSI-LL"),
        new Sat(57490,"Fengyun-3F",1_704_500_000,4_000_000,"AHRPT","LINEAR",6,false,false,66,"现役","CMA","L 波段 1.7 GHz · AHRPT · MERSI-III 多光谱成像"),
        new Sat(56232,"Fengyun-3G",1_704_500_000,4_000_000,"AHRPT","LINEAR",6,false,false,66,"现役","CMA","L 波段 1.7 GHz · AHRPT · 倾斜轨道降水测量"),
        new Sat(65815,"Fengyun-3H",1_704_500_000,4_000_000,"AHRPT","LINEAR",6,false,false,66,"现役","CMA","L 波段 1.7 GHz · AHRPT · MERSI-III 多光谱成像"),
        new Sat(59481,"WSF-M",7_812_000_000L,4_000_000,"AHRPT","LINEAR",6,false,false,70,"现役","USSF","X 波段 7.8 GHz · AHRPT · 微波成像仪"),
        // L 波段 HRIT（静止轨道）：极化按公开规格区分 RHCP 与 LINEAR
        new Sat(60133,"GOES-19 (East)",1_694_100_000,1_205_000,"HRIT","LINEAR",5,true,false,70,"现役","NOAA","75.2°W · L 波段 HRIT · ABI 16 通道全圆盘"),
        new Sat(51850,"GOES-18 (West)",1_694_100_000,1_205_000,"HRIT","LINEAR",5,true,false,70,"现役","NOAA","137.0°W · L 波段 HRIT · ABI 16 通道全圆盘"),
        new Sat(41866,"GOES-16 (备用)",1_694_100_000,1_205_000,"HRIT","LINEAR",5,true,false,70,"备用","NOAA","104.7°W · 在轨备份（GOES-Backup）"),
        new Sat(41836,"Himawari-9",1_687_100_000,1_205_000,"HRIT","RHCP",5,true,false,70,"现役","JMA","140.7°E · L 波段 HRIT · AHI 16 通道全圆盘"),
        new Sat(40267,"Himawari-8 (备用)",1_687_100_000,1_205_000,"HRIT","RHCP",5,true,false,70,"备用","JMA","140.7°E · 在轨待命备份"),
        new Sat(48808,"Fengyun-4B",1_687_500_000,1_205_000,"HRIT","RHCP",5,true,false,68,"现役","CMA","105°E · L 波段 HRIT · AGRI/GHI 快速成像"),
        new Sat(41882,"Fengyun-4A (备用)",1_687_500_000,1_205_000,"HRIT","RHCP",5,true,false,68,"备用","CMA","86.5°E · 在轨备份"),
        new Sat(67246,"Fengyun-4C",1_687_500_000,1_205_000,"HRIT","RHCP",5,true,false,68,"在轨测试","CMA","133°E · AGRI 500 m 真彩 / 250 m 全色 · 在轨测试"),
        new Sat(43491,"Fengyun-2H",1_687_500_000,1_205_000,"HRIT","RHCP",5,true,false,64,"现役","CMA","79°E · 区域静止气象观测"),
        new Sat(28912,"Meteosat-9 (MSG-2)",1_695_150_000,1_205_000,"HRIT","LINEAR",5,true,false,68,"现役","EUMETSAT","45.5°E · 印度洋通道（IOD）"),
        new Sat(38552,"Meteosat-10 (MSG-3)",1_695_150_000,1_205_000,"HRIT","LINEAR",5,true,false,68,"现役","EUMETSAT","0° 服务备份 · SEVIRI 全圆盘"),
        new Sat(40732,"Meteosat-11 (MSG-4)",1_695_150_000,1_205_000,"HRIT","LINEAR",5,true,false,68,"现役","EUMETSAT","0° 欧洲/非洲 5 分钟快速扫描"),
        new Sat(54743,"Meteosat-12 (MTG-I1)",1_695_150_000,1_205_000,"HRIT","LINEAR",5,true,false,70,"现役","EUMETSAT","0° · MTG 主业务星 · FCI 全圆盘 10 分钟"),
        new Sat(64723,"Meteosat-13 (MTG-S1)",1_695_150_000,1_205_000,"HRIT","LINEAR",5,true,false,70,"在轨测试","EUMETSAT","0° · MTG 红外探测星（IRS 大气垂直探测）"),
        new Sat(100530,"Meteosat-14 (MTG-I2)",1_695_150_000,1_205_000,"HRIT","LINEAR",5,true,false,70,"在轨测试","EUMETSAT","0° · MTG-I2 快速成像（待入役命名）"),
        new Sat(55506,"Elektro-L 4",1_691_000_000,1_205_000,"HRIT","RHCP",5,true,false,66,"现役","Roscosmos","14.5°W · L 波段 HRIT · MSU-GS 全圆盘"),
        new Sat(44903,"Elektro-L 3 (备用)",1_691_000_000,1_205_000,"HRIT","RHCP",5,true,false,66,"备用","Roscosmos","76°E · 在轨备份"),
        new Sat(41105,"Elektro-L 2 (备用)",1_691_000_000,1_205_000,"HRIT","RHCP",5,true,false,66,"备用","Roscosmos","14.5°W · 在轨备份（倾斜轨道）"),
        new Sat(67756,"Elektro-L 5",1_691_000_000,1_205_000,"HRIT","RHCP",5,true,false,66,"在轨测试","Roscosmos","14.5°W · 2026 年发射 · 在轨测试"),
        new Sat(43823,"GK-2A",1_695_400_000,1_205_000,"HRIT","RHCP",5,true,false,66,"现役","KMA","128.2°E · L 波段 HRIT · AMI 16 通道"),
        new Sat(39216,"INSAT-3D",1_692_500_000,1_205_000,"HRIT","LINEAR",5,true,false,64,"备用","ISRO","82°E · 在轨备份"),
        new Sat(41752,"INSAT-3DR",1_692_500_000,1_205_000,"HRIT","LINEAR",5,true,false,64,"现役","ISRO","74°E · 成像仪/探测仪 全圆盘"),
        new Sat(58990,"INSAT-3DS",1_692_500_000,1_205_000,"HRIT","LINEAR",5,true,false,64,"现役","ISRO","82°E · 成像仪/探测仪/数据中继"),
        new Sat(47719,"Arktika-M 1",1_692_000_000,1_205_000,"HRIT","LINEAR",5,true,false,62,"现役","Roscosmos","北极高椭圆轨道 · MSU-GS 北极覆盖"),
        new Sat(58584,"Arktika-M 2",1_692_000_000,1_205_000,"HRIT","LINEAR",5,true,false,62,"现役","Roscosmos","北极高椭圆轨道 · MSU-GS 北极覆盖"));

    public static Sat sat(int id){for(var s:CATALOG)if(s.id==id)return s;return null;}

    /** Downlink waveband label for UI grouping (VHF/L/X). */
    public static String band(Sat s){
        if(s==null)return "";
        if(s.hz<200_000_000L)return "VHF 137 MHz";
        if(s.hz<3_000_000_000L)return "L 波段 1.7 GHz";
        return "X 波段 7.8 GHz";
    }
    static Path config(){return FabricLoader.getInstance().getConfigDir().resolve("hamradio-wxsat");}
    record Entry(Orbit orbit,Orbit.Observer observer){}
    private record PassCache(long bucket,Orbit.Observer point,List<Orbit.Pass> passes){}

    private static volatile Map<Integer,Entry> data=Map.of();
    private static final Map<String,PassCache> PASS_CACHE=new ConcurrentHashMap<>();
    private static final Set<String> PASS_PENDING=ConcurrentHashMap.newKeySet();
    private static final ExecutorService PASS_EXEC=Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"wxsat-passes");t.setDaemon(true);return t;});
    private static volatile Map<Integer,Entry> cacheDataRef=Map.of();
    private static volatile ScheduledExecutorService worker;
    private static volatile boolean online=true;
    private static volatile int intervalMin=30;
    private static volatile String source="本地缓存";
    private static volatile Orbit.Observer origin=new Orbit.Observer(Geo.DEFAULT_LAT,Geo.DEFAULT_LON,Geo.DEFAULT_ALT_KM);
    private static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NORMAL).build();

    static long now(){return Instant.now().getEpochSecond();}
    static String utc(long t){return Instant.ofEpochSecond(t).toString().replace('T',' ').replace("Z"," UTC");}

    /** Sets wxsat's default observer and world-coordinate origin together; never touches parent HMR observer. */
    static synchronized void setSite(double lat,double lon,double altKm){
        if(!Double.isFinite(lat))lat=Geo.DEFAULT_LAT;
        if(!Double.isFinite(lon))lon=Geo.DEFAULT_LON;
        lat=Math.clamp(lat,-85.0,85.0);
        lon=Math.IEEEremainder(lon,360.0);
        double km=Double.isFinite(altKm)?Math.clamp(altKm,-1.0,20.0):Geo.DEFAULT_ALT_KM;
        origin=new Orbit.Observer(lat,lon,km);
        Geo.setOrigin(lat,lon);
        PASS_CACHE.clear();
    }

    static void start(MinecraftServer server){
        stop();
        setSite(Geo.DEFAULT_LAT,Geo.DEFAULT_LON,Geo.DEFAULT_ALT_KM);
        WxConfig.load();
        var pool=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"wxsat-orbits");t.setDaemon(true);return t;});
        worker=pool;
        pool.scheduleWithFixedDelay(()->{
            try{refresh(pool);}catch(Exception e){System.err.println("[HamRadio-wxsat] 星历未更新："+e.getClass().getSimpleName());}
        },0,intervalMin,TimeUnit.MINUTES);
    }

    static void stop(){var e=worker;worker=null;if(e!=null)e.shutdownNow();data=Map.of();cacheDataRef=data;PASS_CACHE.clear();PASS_PENDING.clear();}

    static void refresh(ScheduledExecutorService owner) throws Exception {
        Path dir=config();Files.createDirectories(dir);
        var options=dir.resolve("orbit.properties");
        if(!Files.exists(options))Files.writeString(options,
            "# 是否联网更新星历\nonline=true\n\n# 刷新间隔，分钟\ninterval=30\n\n# CelesTrak 分组，weather 是全部气象卫星\ngroup=weather\n");
        Properties cfg=new Properties();try(var in=Files.newBufferedReader(options)){cfg.load(in);}
        online=Boolean.parseBoolean(cfg.getProperty("online","true").trim());
        try{intervalMin=Math.max(5,Integer.parseInt(cfg.getProperty("interval","30").trim()));}catch(NumberFormatException ignored){intervalMin=30;}
        String group=cfg.getProperty("group","weather").trim();

        var tleDir=dir.resolve("orbits");Files.createDirectories(tleDir);
        Map<Integer,String[]> groupTle=online?fetchGroup(group,tleDir):Map.of();

        long now=now();var observer=origin;var result=new HashMap<Integer,Entry>();int hits=0;
        for(Sat s:CATALOG){
            if(s.demo)continue;
            if(worker!=owner||Thread.currentThread().isInterrupted())return;
            var f=tleDir.resolve(s.id+".tle");
            Orbit o=null;

            var pair=groupTle.get(s.id);
            if(pair!=null){
                o=build(pair,s.id,now);
                if(o!=null){hits++;store(f,pair);}
            }
            if(o==null&&online){
                var one=fetchOne(s.id);
                if(one!=null){o=build(one,s.id,now);if(o!=null){hits++;store(f,one);}}
            }
            if(o==null){
                try{if(Files.size(f)<=8192){var local=firstPair(Files.readString(f));if(local!=null)o=build(local,s.id,now);}}catch(Exception ignored){}
            }
            if(o!=null)result.put(s.id,new Entry(o,observer));
        }
        source=hits>0?("CelesTrak "+group+" 组，命中 "+hits+" 颗"):"本地缓存";
        if(worker==owner){data=Map.copyOf(result);PASS_CACHE.clear();}
    }

    private static void store(Path f,String[] pair){
        try{Files.writeString(f,pair[0]+"\n"+pair[1]+"\n",StandardCharsets.US_ASCII);}catch(Exception ignored){}
    }

    private static Map<Integer,String[]> fetchGroup(String group,Path tleDir){
        try{
            String url="https://celestrak.org/NORAD/elements/gp.php?GROUP="+URLEncoder.encode(group,StandardCharsets.UTF_8)+"&FORMAT=TLE";
            var req=HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(12)).header("User-Agent","HamRadio-wxsat/1.4.2").build();
            var res=HTTP.send(req,HttpResponse.BodyHandlers.ofString(StandardCharsets.US_ASCII));
            if(res.statusCode()!=200)return Map.of();
            String body=res.body();
            try{Files.writeString(tleDir.resolve("_group-"+group+".tle"),body,StandardCharsets.US_ASCII);}catch(Exception ignored){}
            var out=new HashMap<Integer,String[]>();
            String[] rows=body.split("\\R");
            for(int i=0;i+2<rows.length;i++){
                if(!rows[i+1].startsWith("1 ")||!rows[i+2].startsWith("2 "))continue;
                int id=norad(rows[i+1]);
                if(id>0)out.put(id,new String[]{rows[i+1].strip(),rows[i+2].strip()});
                i+=2;
            }
            return out;
        }catch(Exception e){return Map.of();}
    }

    private static String[] fetchOne(int id){
        try{
            var req=HttpRequest.newBuilder(URI.create("https://celestrak.org/NORAD/elements/gp.php?CATNR="+id+"&FORMAT=TLE"))
                .timeout(Duration.ofSeconds(8)).header("User-Agent","HamRadio-wxsat/1.4.2").build();
            var res=HTTP.send(req,HttpResponse.BodyHandlers.ofString(StandardCharsets.US_ASCII));
            if(res.statusCode()!=200)return null;
            return firstPair(res.body());
        }catch(Exception e){return null;}
    }

    private static int norad(String line1){
        try{return Integer.parseInt(line1.substring(2,7).trim());}catch(RuntimeException e){return 0;}
    }

    private static String[] firstPair(String txt){
        String[] rows=txt.split("\\R");
        for(int i=0;i+1<rows.length;i++)
            if(rows[i].strip().startsWith("1 ")&&rows[i+1].strip().startsWith("2 "))
                return new String[]{rows[i].strip(),rows[i+1].strip()};
        return null;
    }

    private static Orbit build(String[] pair,int id,long now){
        try{var o=new Orbit(pair[0],pair[1],id);return o.fresh(now)&&o.km(now)!=null?o:null;}catch(RuntimeException e){return null;}
    }

    static Orbit parse(String txt,int id,long now){var p=firstPair(txt);return p==null?null:build(p,id,now);}

    /** 默认原点观测者（用于星历列表等无特定设备场景）。 */
    static Orbit.Observer site(){return origin;}

    /** Per-device observer derived from its world block position: +x east, +z south. */
    static Orbit.Observer observerAt(BlockPos pos){
        double altKm=Math.clamp(pos.getY(),-500,20_000)/1000.0;
        return new Orbit.Observer(Geo.latOf(pos.getZ()),Geo.lonOf(pos.getX()),altKm);
    }

    static Orbit orbitOf(int id){var e=data.get(id);return e==null?null:e.orbit();}

    static Look look(Sat s,long t){return look(s,t,true,origin);}
    static Look look(Sat s,long t,boolean receiver){return look(s,t,receiver,origin);}
    static Look look(Sat s,long t,boolean receiver,Orbit.Observer obs){
        if(s.demo)return receiver?new Look(168,52,1025,0,0):null;
        var e=data.get(s.id);if(e==null||!e.orbit.fresh(t))return null;return look(e.orbit,obs,s.hz,t);
    }
    static Look look(Orbit orbit,Orbit.Observer point,long hz,long t){
        var l=orbit.look(t,point);if(l==null)return null;var a=orbit.look(t-1,point);var b=orbit.look(t+1,point);
        return new Look(l.az(),l.el(),l.range(),a==null||b==null?0:-(b.range()-a.range())*500*hz/299_792_458.0,orbit.epoch());
    }

    private static String passKey(Sat s,long t,Orbit.Observer obs){
        long bucket=(t/(6*3600L))*6*3600L;
        return s.id+"|"+Math.round(obs.lat()*50)+"|"+Math.round(obs.lon()*50)+"|"+Math.round(obs.km()*20)+"|"+bucket;
    }
    private static PassCache cachedPassList(Sat s,long t,Orbit.Observer obs,boolean schedule){
        if(s==null)return null;
        var e=data.get(s.id);
        if(e==null||!e.orbit.fresh(t)||obs==null||s.geo()||s.demo())return null;
        if(cacheDataRef!=data){PASS_CACHE.clear();cacheDataRef=data;}
        if(PASS_CACHE.size()>256){long cur=(t/(6*3600L))*6*3600L;PASS_CACHE.entrySet().removeIf(k->k.getValue().bucket()<cur);}
        String key=passKey(s,t,obs);
        PassCache pc=PASS_CACHE.get(key);
        if(pc!=null)return pc;
        if(schedule)schedulePass(s.id,obs,t,key);
        return null;
    }
    /** Computes a satellite's pass list off the server thread and fills PASS_CACHE; duplicate requests coalesce. */
    private static void schedulePass(int sid,Orbit.Observer obs,long t,String key){
        var w=worker;
        if(w==null||!PASS_PENDING.add(key))return;
        try{
            PASS_EXEC.execute(()->{
                try{
                    if(worker==null)return;
                    var e=data.get(sid);
                    if(e==null||!e.orbit.fresh(now()))return;
                    long bucket=(t/(6*3600L))*6*3600L;
                    var list=e.orbit.passes(bucket,obs);
                    if(worker!=null&&cacheDataRef==data)PASS_CACHE.put(key,new PassCache(bucket,obs,list));
                }catch(RuntimeException ignored){
                }finally{PASS_PENDING.remove(key);}
            });
        }catch(RuntimeException ex){PASS_PENDING.remove(key);}
    }
    /** Non-blocking first pass for catalog rows: cache hit, else schedule background work and return null. */
    static Orbit.Pass cachedPass(Sat s,long t,Orbit.Observer obs){
        PassCache pc=cachedPassList(s,t,obs,true);
        if(pc==null)return null;
        for(var p:pc.passes())if(p.set()>t)return p;
        return null;
    }
    /** Next passes for scheduler UI (active LEO satellites only), served from the same 6-hour bucket cache as pass(). */
    public static List<Orbit.Pass> passes(Sat s,long t,Orbit.Observer obs,int max){
        if(s==null||s.geo()||s.demo()||obs==null||max<=0)return List.of();
        if(cacheDataRef!=data){PASS_CACHE.clear();cacheDataRef=data;}
        PassCache pc=cachedPassList(s,t,obs,false);
        if(pc==null){
            // Scheduling UI expects a ready list: compute one satellite synchronously (tens of ms on first open).
            var e=data.get(s.id);
            if(e==null||!e.orbit.fresh(t))return List.of();
            long bucket=(t/(6*3600L))*6*3600L;
            String key=passKey(s,t,obs);
            pc=PASS_CACHE.computeIfAbsent(key,k->new PassCache(bucket,obs,e.orbit.passes(bucket,obs)));
        }
        var out=new ArrayList<Orbit.Pass>();
        for(var p:pc.passes()){if(p.set()>t){out.add(p);if(out.size()>=max)break;}}
        return out;
    }

    /** Triggers an asynchronous TLE refresh without blocking the server tick. */
    static void requestRefresh(){
        var w=worker;
        if(w==null)return;
        try{w.execute(()->{try{refresh((ScheduledExecutorService)w);}catch(Exception ignored){}});}catch(Exception ignored){}
    }

    static Orbit.Pass pass(Sat s,long t){return pass(s,t,origin);}
    static Orbit.Pass pass(Sat s,long t,Orbit.Observer obs){
        if(s==null)return null;
        PassCache pc=cachedPassList(s,t,obs,false);
        if(pc==null){
            var e=data.get(s.id);
            if(s==null||e==null||!e.orbit.fresh(t)||obs==null||s.geo()||s.demo())return null;
            long bucket=(t/(6*3600L))*6*3600L;
            String key=passKey(s,t,obs);
            pc=PASS_CACHE.computeIfAbsent(key,k->new PassCache(bucket,obs,e.orbit.passes(bucket,obs)));
        }
        for(var p:pc.passes())if(p.set()>t)return p;
        return null;
    }

    /** Sub-satellite point {latDeg, lonDeg, altKm} from SGP4 ECI position rotated into ECEF with GMST. */
    static double[] subPoint(Orbit o,long utc){
        if(o==null)return null;double[] r=o.km(utc);if(r==null)return null;
        return ecefToGeodetic(r,utc);
    }
    private static double[] ecefCoords(Orbit o,long utc){
        double[] r=o.km(utc);if(r==null)return null;
        double jd=utc/86400.0+2440587.5, t=(jd-2451545.0)/36525.0;
        double g=Math.toRadians((280.46061837+360.98564736629*(jd-2451545.0)+.000387933*t*t-t*t*t/38710000)%360);
        return new double[]{Math.cos(g)*r[0]+Math.sin(g)*r[1],-Math.sin(g)*r[0]+Math.cos(g)*r[1],r[2]};
    }
    private static double[] ecefToGeodetic(double[] r,long unused){
        double x=r[0],y=r[1],z=r[2];
        double lon=Math.toDegrees(Math.atan2(y,x)), p=Math.hypot(x,y), e2=.00669437999014;
        double lat=Math.atan2(z,p*(1-e2));
        for(int i=0;i<4;i++){double s=Math.sin(lat);double n=6378.137/Math.sqrt(1-e2*s*s);lat=Math.atan2(z+e2*n*s,p);}
        double altKm=(p/Math.cos(lat))-6378.137/Math.sqrt(1-e2*Math.sin(lat)*Math.sin(lat));
        return new double[]{Math.toDegrees(lat),lon,altKm};
    }
    /** Sub-satellite point at fractional epoch seconds with linear ECEF interpolation (smooth 0.5 s line cadence). */
    static double[] subPointAt(Orbit o,double utcSec){
        if(o==null)return null;
        long base=(long)Math.floor(utcSec);double frac=utcSec-base;
        if(frac<1e-9){var c=ecefCoords(o,base);return c==null?null:ecefToGeodetic(c,base);}
        double[] a=ecefCoords(o,base); double[] b=ecefCoords(o,base+1);
        if(a==null||b==null)return null;
        return ecefToGeodetic(new double[]{a[0]+(b[0]-a[0])*frac,a[1]+(b[1]-a[1])*frac,a[2]+(b[2]-a[2])*frac},base);
    }

    /** Ground-track heading clockwise from north at epoch utc. */
    static double groundHeading(Orbit o,long utc){
        double[] a=subPoint(o,utc-5); double[] b=subPoint(o,utc+5);
        if(a==null||b==null)return 0;
        return Geo.bearing(a[0],a[1],b[0],b[1]);
    }

    /** Realistic transmitter off-air schedule (only active when realism.properties realistic_schedule=true). */
    static boolean transmitterOnAir(Sat s,long utc){
        if(s==null||!WxConfig.realisticSchedule||s.geo())return true;
        // Deterministic schedule windows: LRPT cycles in 2 h blocks (3 of every 16 hours off-air); APT occasional maintenance blocks.
        long block=Math.floorDiv(utc,7200L)+(long)s.id()*37L;
        int mod=s.mode.equals("LRPT")?16:48;
        return Math.floorMod(block*31L+17L,mod)>=3;
    }
    static String scheduleNote(Sat s,long utc){
        return transmitterOnAir(s,utc)?"按计划播发中":"发射机停播窗口（realistic_schedule=true）";
    }

    static boolean online(){return online;}
    static String source(){return source;}
    private Orbits(){}
}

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
import net.minecraft.server.MinecraftServer;
import radio.WxParent;
import radio.orbit.Orbit;

/**
 * 卫星目录与星历。
 *
 * <p>目录只放本模组能直接解调的现役气象卫星：137 MHz 的 APT、137 MHz 的 LRPT、1.7 GHz 的 HRIT。
 * X 波段（AHRPT / HRPT）那批没有列进来，因为本模组还没有对应解调链。
 *
 * <p>星历默认联网更新：先按组（默认 weather）向 CelesTrak 拉一次拿全，缺的再按 NORAD 单独补；
 * 拉到的 TLE 落到 {@code config/hamradio-wxsat/orbits/<id>.tle}，断网时用本地缓存。
 * 开关与刷新间隔在 {@code config/hamradio-wxsat/orbit.properties}。
 */
public final class Orbits {
    public record Sat(int id,String name,long hz,int width,String mode,String polar,double threshold,boolean geo,boolean demo,double eirp){}
    public record Look(double az,double el,double km,double doppler,long epoch){}

    /**
     * 现役气象卫星全表，按下行频段分组。NORAD 编号取自 CelesTrak 的 weather 分组，
     * 频率取各自公开的下行主频。AHRPT 那一组（1.7 GHz / X 波段）本版本只做跟踪与过境预报，
     * 解调链还没有实现，界面上会标出「仅跟踪」。
     */
    public static final List<Sat> CATALOG=List.of(
        // 137 MHz APT：NOAA 极轨，模拟慢扫描，1 行 2080 采样
        new Sat(25338,"NOAA-15",137_620_000,38_000,"APT","RHCP",6,false,false,46),
        new Sat(28654,"NOAA-18",137_912_500,38_000,"APT","RHCP",6,false,false,46),
        new Sat(33591,"NOAA-19",137_100_000,38_000,"APT","RHCP",6,false,false,46),
        // 137 MHz LRPT：Meteor-M 数字慢扫描，72k/80k QPSK
        new Sat(44387,"Meteor-M2 2",137_100_000,150_000,"LRPT","RHCP",4,false,false,50),
        new Sat(57166,"Meteor-M2 3",137_900_000,150_000,"LRPT","RHCP",4,false,false,50),
        new Sat(59051,"Meteor-M2 4",137_100_000,150_000,"LRPT","RHCP",4,false,false,50),
        // 1.7 GHz / X 波段 AHRPT：极轨高码率，仅跟踪
        new Sat(38771,"Metop-B",1_701_300_000,4_000_000,"AHRPT","LINEAR",6,false,false,66),
        new Sat(43689,"Metop-C",1_701_300_000,4_000_000,"AHRPT","LINEAR",6,false,false,66),
        new Sat(65159,"Metop-SG A1",1_701_300_000,4_000_000,"AHRPT","LINEAR",6,false,false,66),
        new Sat(43013,"NOAA-20 (JPSS-1)",1_707_000_000,4_000_000,"AHRPT","LINEAR",6,false,false,66),
        new Sat(54234,"NOAA-21 (JPSS-2)",1_707_000_000,4_000_000,"AHRPT","LINEAR",6,false,false,66),
        new Sat(43010,"Fengyun-3D",1_704_500_000,4_000_000,"AHRPT","LINEAR",6,false,false,66),
        new Sat(49008,"Fengyun-3E",1_704_500_000,4_000_000,"AHRPT","LINEAR",6,false,false,66),
        new Sat(57490,"Fengyun-3F",1_704_500_000,4_000_000,"AHRPT","LINEAR",6,false,false,66),
        new Sat(56232,"Fengyun-3G",1_704_500_000,4_000_000,"AHRPT","LINEAR",6,false,false,66),
        new Sat(65815,"Fengyun-3H",1_704_500_000,4_000_000,"AHRPT","LINEAR",6,false,false,66),
        new Sat(59481,"WSF-M",7_812_000_000L,4_000_000,"AHRPT","LINEAR",6,false,false,70),
        // 1.7 GHz HRIT/LRIT：静止轨道凝视
        new Sat(60133,"GOES-19 (East)",1_694_100_000,1_205_000,"HRIT","LINEAR",5,true,false,70),
        new Sat(51850,"GOES-18 (West)",1_694_100_000,1_205_000,"HRIT","LINEAR",5,true,false,70),
        new Sat(41866,"GOES-16 (备用)",1_694_100_000,1_205_000,"HRIT","LINEAR",5,true,false,70),
        new Sat(41836,"Himawari-9",1_687_100_000,1_205_000,"HRIT","LINEAR",5,true,false,70),
        new Sat(40267,"Himawari-8 (备用)",1_687_100_000,1_205_000,"HRIT","LINEAR",5,true,false,70),
        new Sat(54810,"Fengyun-4B",1_687_500_000,1_205_000,"HRIT","LINEAR",5,true,false,68),
        new Sat(41882,"Fengyun-4A (备用)",1_687_500_000,1_205_000,"HRIT","LINEAR",5,true,false,68),
        new Sat(28912,"Meteosat-9",1_695_150_000,1_205_000,"HRIT","LINEAR",5,true,false,68),
        new Sat(38552,"Meteosat-10",1_695_150_000,1_205_000,"HRIT","LINEAR",5,true,false,68),
        new Sat(40732,"Meteosat-11",1_695_150_000,1_205_000,"HRIT","LINEAR",5,true,false,68),
        new Sat(54743,"Meteosat-12 (MTG-I1)",1_695_150_000,1_205_000,"HRIT","LINEAR",5,true,false,70),
        new Sat(55506,"Elektro-L 4",1_691_000_000,1_205_000,"HRIT","LINEAR",5,true,false,66),
        new Sat(44903,"Elektro-L 3 (备用)",1_691_000_000,1_205_000,"HRIT","LINEAR",5,true,false,66),
        new Sat(43823,"GK-2A",1_692_140_000,1_205_000,"HRIT","LINEAR",5,true,false,66),
        new Sat(39216,"INSAT-3D",1_692_500_000,1_205_000,"HRIT","LINEAR",5,true,false,64),
        new Sat(41752,"INSAT-3DR",1_692_500_000,1_205_000,"HRIT","LINEAR",5,true,false,64),
        new Sat(58990,"INSAT-3DS",1_692_500_000,1_205_000,"HRIT","LINEAR",5,true,false,64),
        new Sat(47719,"Arktika-M 1",1_692_000_000,1_205_000,"HRIT","LINEAR",5,true,false,62),
        new Sat(58584,"Arktika-M 2",1_692_000_000,1_205_000,"HRIT","LINEAR",5,true,false,62));

    public static Sat sat(int id){for(var s:CATALOG)if(s.id==id)return s;return null;}
    static Path config(){return FabricLoader.getInstance().getConfigDir().resolve("hamradio-wxsat");}
    record Entry(Orbit orbit,Orbit.Observer observer,List<Orbit.Pass> passes){}

    private static volatile Map<Integer,Entry> data=Map.of();
    private static volatile ScheduledExecutorService worker;
    private static volatile boolean online=true;
    private static volatile int intervalMin=30;
    private static volatile String source="本地缓存";
    private static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NORMAL).build();

    static long now(){return Instant.now().getEpochSecond();}
    static String utc(long t){return Instant.ofEpochSecond(t).toString().replace('T',' ').replace("Z"," UTC");}

    static void start(MinecraftServer server){
        stop();
        var pool=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"wxsat-orbits");t.setDaemon(true);return t;});
        worker=pool;
        pool.scheduleWithFixedDelay(()->{
            try{refresh(pool);}catch(Exception e){System.err.println("[HamRadio-wxsat] 星历未更新："+e.getClass().getSimpleName());}
        },0,intervalMin,TimeUnit.MINUTES);
    }

    static void stop(){var e=worker;worker=null;if(e!=null)e.shutdownNow();data=Map.of();}

    /** 读配置、拉 TLE、算过境；第一次跑就把 TLE 落到本地。 */
    static void refresh(ScheduledExecutorService owner) throws Exception {
        Path dir=config();Files.createDirectories(dir);
        var options=dir.resolve("orbit.properties");
        if(!Files.exists(options))Files.writeString(options,
            "# 是否联网更新星历\nonline=true\n\n# 刷新间隔，分钟\ninterval=30\n\n# CelesTrak 分组，weather 是全部气象卫星\ngroup=weather\n");
        Properties cfg=new Properties();try(var in=Files.newBufferedReader(options)){cfg.load(in);}
        online=Boolean.parseBoolean(cfg.getProperty("online","true").trim());
        intervalMin=Math.max(5,Integer.parseInt(cfg.getProperty("interval","30").trim()));
        String group=cfg.getProperty("group","weather").trim();

        var tleDir=dir.resolve("orbits");Files.createDirectories(tleDir);
        Map<Integer,String[]> groupTle=online?fetchGroup(group,tleDir):Map.of();

        long now=now();var observer=site;var result=new HashMap<Integer,Entry>();int hits=0;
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
            if(o!=null)result.put(s.id,new Entry(o,observer,s.geo?List.of():o.passes(now,observer)));
        }
        source=hits>0?("CelesTrak "+group+" 组，命中 "+hits+" 颗"):"本地缓存";
        if(worker==owner)data=Map.copyOf(result);
    }

    private static void store(Path f,String[] pair){
        try{Files.writeString(f,pair[0]+"\n"+pair[1]+"\n",StandardCharsets.US_ASCII);}catch(Exception ignored){}
    }

    /** 拉整组 TLE，得到 NORAD -> {line1,line2}。 */
    private static Map<Integer,String[]> fetchGroup(String group,Path tleDir){
        try{
            String url="https://celestrak.org/NORAD/elements/gp.php?GROUP="+URLEncoder.encode(group,StandardCharsets.UTF_8)+"&FORMAT=TLE";
            var req=HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(12)).header("User-Agent","HamRadio-wxsat/1.1.0").build();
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
                .timeout(Duration.ofSeconds(8)).header("User-Agent","HamRadio-wxsat/1.1.0").build();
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
    /** 观测点：世界原点 (0,0) 为北京，1 格 = 1 米，+z 向南、+x 向东。 */
    private static Orbit.Observer site=new Orbit.Observer(39.9042,116.4074,.044);
    static Orbit.Observer site(){return site;}
    static void site(double x,double z,double y){
        double lat=Math.clamp(39.9042+z/111320.0,-89.9,89.9);
        double lon=116.4074+x/(111320.0*Math.cos(Math.toRadians(39.9042)));
        if(lon>180)lon-=360;if(lon<-180)lon+=360;
        site=new Orbit.Observer(lat,lon,Math.clamp(y,0,25000)/1000);
    }
    static Look look(Sat s,long t){return look(s,t,false);}
    static Look look(Sat s,long t,boolean receiver){
        if(s.demo)return receiver?new Look(168,52,1025,0,0):null;
        var e=data.get(s.id);if(e==null||!e.orbit.fresh(t))return null;return look(e.orbit,site,s.hz,t);
    }
    static Look look(Orbit orbit,Orbit.Observer point,long hz,long t){
        var l=orbit.look(t,point);if(l==null)return null;var a=orbit.look(t-1,point);var b=orbit.look(t+1,point);
        return new Look(l.az(),l.el(),l.range(),a==null||b==null?0:-(b.range()-a.range())*500*hz/299_792_458.0,orbit.epoch());
    }
    static Orbit.Pass pass(Sat s,long t){
        var e=data.get(s.id);
        return e==null||!e.orbit.fresh(t)||!e.observer.equals(site)?null:e.passes.stream().filter(p->p.set()>t).findFirst().orElse(null);
    }
    static boolean online(){return online;}
    static String source(){return source;}
    private Orbits(){}
}

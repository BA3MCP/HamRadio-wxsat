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

import java.util.*;
import java.nio.file.*;
import java.util.concurrent.*;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import radio.WxParent;
import radio.orbit.Orbit;
import static wxsat.WxEntity.*;

public final class Station {
    private static final int[] RATES={48_000,1_024_000,2_560_000,6_000_000}, GAINS={0,8,16,24,32,40,48};
    private static final Set<String> POL=Set.of("RHCP","LHCP","LINEAR");
    private static final Map<UUID,Session> SESSIONS=new HashMap<>();
    private static final Map<UUID,Map<Ref,Job>> JOBS=new HashMap<>();
    private static final Map<UUID,Long> NEXT=new HashMap<>();
    private static final Map<String,Recent> RECENT=new HashMap<>();
    private static String recentKey(UUID owner,Ref ref){return RecordingRules.pendingSlotKey(owner.toString(),ref.pos().asLong(),ref.serial().toString(),ref.slot());}
    private static final Map<UUID,Listen> LISTEN=new HashMap<>();
    private static final ExecutorService FILES=Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"wxsat-gallery");t.setDaemon(true);return t;});
    private static final Set<String> FILE_BUSY=ConcurrentHashMap.newKeySet();
    private static final Map<String,UUID> LATEST_SAVE=new HashMap<>();
    private static boolean reservationsDirty;
    private static long rrCursor;
    record AutoEntry(UUID owner,String dimension,long pos){}
    private static final Map<Long,AutoEntry> AUTO_STATIONS=new ConcurrentHashMap<>();
    private static final Map<UUID,LiveMetrics> LAST_METRICS=new HashMap<>();
    private record LiveMetrics(int satId,double snr,double error,double hz,double doppler,int rate,int gain,long utc){}
    private record Session(ServerLevel level,Ref ref,boolean catalog){}
    private record Listen(boolean enabled,boolean speaker){}
    private record Recent(UUID owner,Ref ref,ServerLevel level,int sat,Reception.Tune tune,Images.Scan capture,String note){}
    enum Phase { SCHEDULED, RECORDING }
    static final class Job {
        final Ref station;final ServerLevel level;final int sat;final Reception.Tune tune;final long rise,set;final UUID owner;
        Phase phase;Images.Scan scan;String label="";boolean checked;double snr;int frameCount;
        long failSinceMs=-1;
        Job(ServerPlayer p,At at,int sat,Reception.Tune tune,long rise,long set,Phase phase){this(p.getUUID(),p.level(),at.ref(),sat,tune,rise,set,phase);}
        Job(UUID owner,ServerLevel level,Ref station,int sat,Reception.Tune tune,long rise,long set,Phase phase){this.owner=owner;this.station=station;this.level=level;this.sat=sat;this.tune=tune;this.rise=rise;this.set=set;this.phase=phase;}
        void resumeFromOutage(long nowMs){if(failSinceMs>=0){if(scan!=null)scan.startMillis+=RecordingRules.outagePauseShiftMs(failSinceMs,nowMs);failSinceMs=-1;}}
        boolean abnormalStatus(String s){return s!=null&&s.startsWith("链路异常观察中");}
    }
    static int index(WxEntity.Unit u){return Orbits.sat(u.target)==null?33591:u.target;}
    private static Reception.Tune tune(WxEntity.Unit u){return new Reception.Tune(u.hz,u.rate,u.gain,u.polar,(u.setting&1)!=0,(u.setting&2)!=0,Math.clamp(u.volume-60,0,3));}
    public static void close(ServerPlayer p){
        SESSIONS.remove(p.getUUID());NEXT.remove(p.getUUID());LISTEN.remove(p.getUUID());LAST_METRICS.remove(p.getUUID());
        JOBS.computeIfPresent(p.getUUID(),(k,v)->v.isEmpty()?null:v);
    }
    static void start(MinecraftServer server){
        Orbits.start(server);loadAutoRecord(server);long now=Orbits.now();
        for(var q:Reservations.load(server)){
            if(!Reservations.eligible(q,now)||Orbits.sat(q.satellite())==null||Orbits.sat(q.satellite()).demo()||Orbits.sat(q.satellite()).geo())continue;
            try{
                var level=server.getLevel(ResourceKey.create(Registries.DIMENSION,Identifier.parse(q.dimension())));if(level==null)continue;
                var ref=new Ref(BlockPos.of(q.pos()),MAIN,q.unit());var owned=jobs(q.owner());
                if(owned.size()<3)owned.put(ref,new Job(q.owner(),level,ref,q.satellite(),q.tune(),q.rise(),q.set(),Phase.SCHEDULED));
            }catch(RuntimeException ignored){}
        }
    }
    private static Future<?> saveReservations(MinecraftServer server){
        var q=JOBS.values().stream().flatMap(x->x.values().stream()).filter(j->j.phase==Phase.SCHEDULED)
            .map(j->new Reservations.Request(j.owner,j.level.dimension().identifier().toString(),j.station.pos().asLong(),j.station.serial(),j.sat,j.tune,j.rise,j.set)).limit(16).toList();
        return FILES.submit(()->Reservations.save(server,q));
    }
    static void stop(MinecraftServer s){
        // Flush every in-progress scan (with enough rows) into the gallery before clearing session state.
        for(var owned:List.copyOf(JOBS.values()))for(Job j:List.copyOf(owned.values()))if(j.scan!=null&&RecordingRules.canSave(j.scan.row))endJob(null,j,true,null);
        try{FILES.submit(()->{}).get(8,TimeUnit.SECONDS);}catch(Exception ignored){}
        try{saveReservations(s).get(2,TimeUnit.SECONDS);}catch(Exception ignored){}
        Orbits.stop();SESSIONS.clear();NEXT.clear();LISTEN.clear();JOBS.clear();RECENT.clear();FILE_BUSY.clear();Wiring.clear();LATEST_SAVE.clear();LAST_METRICS.clear();reservationsDirty=false;LrptLink.clearBuffers();
    }
    static At current(ServerPlayer p,Session s){
        if(s==null||s.catalog||s.level!=p.level()||Vec3.atCenterOf(s.ref.pos()).distanceToSqr(p.position())>Math.pow(Math.max(4.5,p.blockInteractionRange()+1.5),2))return null;
        At a=WxEntity.at(p.level(),s.ref);return a!=null&&a.e().access(p)?a:null;
    }
    static void open(ServerPlayer p,WxEntity e,int slot){
        At a=new At(e,slot,e.units[slot]);if(a.u()==null)return;
        if(a.u().id.equals("station_pc")){String power=power(p.level(),a);if(power!=null){WxBlock.msg(p,power);return;}}
        SESSIONS.put(p.getUUID(),new Session(p.level(),a.ref(),false));state(p,a,"open");
    }
    private static String power(ServerLevel l,At a){if(a.u().failed)return "设备损坏：潜行持铁锭右键修复";if(a.u().id.equals("inline_lna"))return "由下游同轴偏置供电";if(a.u().id.equals("sdr_dongle"))return "由 USB 供电";var p=new Wiring.Budget();return p.add(l,a,a.u().model().watts())?null:p.problem;}
    private static Map<String,Object> catalogData(ServerPlayer p){
        long t=Orbits.now();var point=Orbits.observerAt(BlockPos.containing(p.position()));var rows=new ArrayList<Map<String,Object>>();
        for(var sat:Orbits.CATALOG){
            var out=new LinkedHashMap<String,Object>();
            out.put("id",sat.id());out.put("name",sat.name());out.put("hz",sat.hz());out.put("mode",sat.mode());out.put("demo",sat.demo());out.put("geo",sat.geo());
            out.put("status",sat.status());out.put("operator",sat.operator());out.put("note",sat.note());out.put("band",Orbits.band(sat));
            out.put("width",sat.width());out.put("polar",sat.polar());out.put("threshold",sat.threshold());out.put("eirp",sat.eirp());
            var look=Orbits.look(sat,t,true,point);out.put("look",look);out.put("pass",sat.geo()||sat.demo()?null:Orbits.cachedPass(sat,t,point));out.put("onAir",Orbits.transmitterOnAir(sat,t));rows.add(out);
        }
        var m=new LinkedHashMap<String,Object>();
        m.put("utc",t);m.put("lat",point.lat());m.put("lon",point.lon());m.put("sample",false);m.put("online",Orbits.online());m.put("source",Orbits.source());m.put("sats",rows);
        // Hard guarantee: the catalog must fit Protocol.State's 32k-character packet cap.
        if(Protocol.JSON.toJson(m).length()>30_000){for(var r:rows)r.remove("note");}
        return m;
    }
    private static void list(ServerPlayer p,boolean opening){Protocol.state(p,opening?"catalog_open":"catalog",catalogData(p));}
    private static void sendPasses(ServerPlayer p,int sid){
        var sat=Orbits.sat(sid);if(sat==null)return;
        long t=Orbits.now();var obs=Orbits.observerAt(BlockPos.containing(p.position()));
        var rows=new ArrayList<Map<String,Object>>();
        for(var pass:Orbits.passes(sat,t,obs,12)){
            var q=new LinkedHashMap<String,Object>();q.put("rise",pass.rise());q.put("peak",pass.peak());q.put("set",pass.set());q.put("max",pass.max());rows.add(q);
        }
        var m=new LinkedHashMap<String,Object>();m.put("id",sid);m.put("name",sat.name());m.put("utc",t);m.put("geo",sat.geo());m.put("demo",sat.demo());m.put("passes",rows);
        Protocol.state(p,"passes",m);
    }
    static void command(ServerPlayer p,Protocol.Command c){
        long tick=p.level().getGameTime();UUID id=p.getUUID();if(p.isSpectator())return;
        if(c.op().equals("close")){close(p);return;}
        long prev=NEXT.getOrDefault(id,Long.MIN_VALUE/2);if(tick>=prev&&tick-prev<2)return;NEXT.put(id,tick);
        if(c.op().equals("sats")){if(SESSIONS.containsKey(id))Protocol.state(p,"sats",catalogData(p));return;}
        if(c.op().equals("passes")){if(SESSIONS.containsKey(id)){try{sendPasses(p,Integer.parseInt(c.arg().trim()));}catch(NumberFormatException ignored){}}return;}
        if(c.op().equals("refresh_orbits")){if(SESSIONS.containsKey(id)){Orbits.requestRefresh();Protocol.state(p,"notice",Map.of("msg","正在后台刷新星历（CelesTrak TLE）…"));}return;}
        if(c.op().equals("catalog")){
            if(WxParent.panel(p)){boolean opening=!SESSIONS.containsKey(id)||!SESSIONS.get(id).catalog;SESSIONS.put(id,new Session(p.level(),null,true));list(p,opening);}return;
        }
        At a=current(p,SESSIONS.get(id));if(a==null)return;
        var u=a.u();var l=p.level();
        try{
            switch(c.op()){
                case "poll"->{state(p,a,"state");return;}
                case "port"->{Wiring.select(p,a,Integer.parseInt(c.arg()));return;}
                case "unplug"->{int port=Integer.parseInt(c.arg());if(port>=0&&port<u.model().ports().size()&&u.links.containsKey(port)){Wiring.unlink(l,a,port);WxBlock.msg(p,"已断开，不退线材。");}}
                case "adapter_out"->{int port=Integer.parseInt(c.arg());if(!u.links.containsKey(port)){String item=u.adapters.remove(port);if(item!=null)p.getInventory().placeItemBackInInventory(new net.minecraft.world.item.ItemStack(WxMod.ITEMS.get(item)));}}
                case "toggle"->{if(!u.id.equals("station_pc"))u.enabled=!u.enabled;}
                case "setting"->{if(!u.id.equals("station_pc"))u.setting=(u.setting+1)%switch(u.id){case "coax_switch"->2;case "mast_box"->3;default->4;};}
                case "volume"->{if(u.id.equals("speaker"))u.volume=Math.clamp(Integer.parseInt(c.arg()),0,100);}
                case "squelch"->{if(u.id.equals("speaker")||u.id.equals("station_pc"))u.squelch=Math.clamp(Integer.parseInt(c.arg()),-15,35);}
                case "aim"->{if(u.model().antenna()||u.id.equals("rotator")){
                    String[] v=c.arg().split(",",-1);if(v.length!=2)return;
                    double az=normalize(Double.parseDouble(v[0])),el=clamp(Double.parseDouble(v[1]),0,90);
                    if(u.id.equals("rotator")){
                        if(power(l,a)!=null){WxBlock.msg(p,"云台无电");return;}
                        var top=a.e().getBlockPos().above();if(l.hasChunkAt(top)&&l.getBlockEntity(top) instanceof WxEntity ant&&ant.units[MAIN]!=null&&ant.units[MAIN].model().antenna()&&!Reception.rotationClear(l,ant,az,el)){WxBlock.msg(p,"转动受阻，检查天线周边净空。");return;}
                        var b=new Wiring.Budget();if(!b.add(l,a,60)||!b.commit(l))return;u.target=0;
                    }else if(!Reception.rotationClear(l,a.e(),az,el)){WxBlock.msg(p,"转动受阻，检查天线周边净空。");return;}
                    u.az=az;u.el=el;u.status="手动指向";
                    if(u.id.equals("rotator")){var top=a.e().getBlockPos().above();if(l.hasChunkAt(top)&&l.getBlockEntity(top) instanceof WxEntity ant&&ant.units[MAIN]!=null&&ant.units[MAIN].model().antenna()){ant.units[MAIN].az=u.az;ant.units[MAIN].el=u.el;ant.sync();}}
                }}
                case "track"->{if(u.id.equals("rotator")){int n=Integer.parseInt(c.arg());if(n==0||Orbits.sat(n)!=null&&!Orbits.sat(n).demo()){u.target=n;u.status=n==0?"停止跟踪":"自动跟踪待命";}}}
                default->{if(!u.id.equals("station_pc"))return;pcCommand(p,a,c);}
            }
            u.enabled=u.enabled||u.id.equals("station_pc");a.e().sync();if(!Set.of("gallery","view").contains(c.op()))state(p,a,"state");
        }catch(IllegalArgumentException ignored){}
    }
    private static Map<Ref,Job> jobs(UUID p){return JOBS.computeIfAbsent(p,x->new HashMap<>());}
    private static void pcCommand(ServerPlayer p,At a,Protocol.Command c){
        var u=a.u();var id=p.getUUID();
        switch(c.op()){
            case "sat"->{var sat=Orbits.sat(Integer.parseInt(c.arg()));if(sat!=null){u.target=sat.id();u.hz=sat.hz();u.rate=sat.width()>600_000?2_560_000:1_024_000;u.polar=sat.polar();}}
            case "schedule_sat","record_sat"->{var sat=Orbits.sat(Integer.parseInt(c.arg().trim()));if(sat!=null){u.target=sat.id();u.hz=sat.hz();u.rate=sat.width()>600_000?2_560_000:1_024_000;u.polar=sat.polar();startJob(p,a,c.op().equals("schedule_sat"));}}
            case "frequency"->u.hz=Math.clamp(Long.parseLong(c.arg()),24_000_000L,1_800_000_000L);
            case "rate"->{int r=Integer.parseInt(c.arg());if(Arrays.stream(RATES).anyMatch(v->v==r))u.rate=r;}
            case "gain"->{int g=Integer.parseInt(c.arg());if(Arrays.stream(GAINS).anyMatch(v->v==g))u.gain=g;}
            case "polar"->{if(POL.contains(c.arg()))u.polar=c.arg();}
            case "bias"->u.setting^=1;
            case "doppler"->u.setting^=2;
            case "receiver"->u.volume=60+Math.clamp(Integer.parseInt(c.arg()),0,3);
            case "listen"->{Listen x=LISTEN.getOrDefault(id,new Listen(false,false));LISTEN.put(id,new Listen(!x.enabled,x.speaker));}
                case "preset_save"->{if(u.id.equals("station_pc")){var srv=p.level().getServer();String bk="preset";if(!FILE_BUSY.add(bk))return;
                    FILES.submit(()->{try{
                        var dir=srv.getWorldPath(LevelResource.ROOT).resolve("hamradio-wxsat/presets");Files.createDirectories(dir);
                        var o=new com.google.gson.JsonObject();o.addProperty("version",1);o.addProperty("hz",u.hz);o.addProperty("rate",u.rate);o.addProperty("gain",u.gain);
                        o.addProperty("polar",u.polar);o.addProperty("setting",u.setting);o.addProperty("volume",u.volume);o.addProperty("squelch",u.squelch);o.addProperty("autoRecord",u.autoRecord);
                        Files.writeString(dir.resolve("station_preset.json"),Protocol.JSON.toJson(o));
                        srv.execute(()->{if(srv.getPlayerList().getPlayer(id)!=null)WxBlock.msg(p,"预设已导出");});
                    }catch(Exception ex){}finally{FILE_BUSY.remove(bk);}});
                }return;}
                case "preset_load"->{if(u.id.equals("station_pc")){var srv=p.level().getServer();String bk="preset";if(!FILE_BUSY.add(bk))return;
                    FILES.submit(()->{try{
                        var file=srv.getWorldPath(LevelResource.ROOT).resolve("hamradio-wxsat/presets/station_preset.json");
                        if(!Files.isRegularFile(file)){srv.execute(()->{if(srv.getPlayerList().getPlayer(id)!=null)WxBlock.msg(p,"未找到预设文件");});return;}
                        var o=Protocol.JSON.fromJson(Files.readString(file),com.google.gson.JsonObject.class);
                        srv.execute(()->{var pl=srv.getPlayerList().getPlayer(id);if(pl==null)return;
                            u.hz=Math.clamp(o.get("hz").getAsLong(),24_000_000L,1_800_000_000L);u.rate=Math.clamp(o.get("rate").getAsInt(),48_000,6_000_000);
                            u.gain=Math.clamp(o.get("gain").getAsInt(),0,48);String pol=o.get("polar").getAsString();if(POL.contains(pol))u.polar=pol;
                            u.setting=Math.clamp(o.get("setting").getAsInt(),0,3);u.volume=Math.clamp(o.get("volume").getAsInt(),0,100);
                            u.squelch=Math.clamp(o.get("squelch").getAsInt(),-15,35);
                            a.e().sync();WxBlock.msg(pl,"预设已导入");state(pl,a,"state");});
                    }catch(Exception ex){}finally{FILE_BUSY.remove(bk);}});
                }return;}
case "auto_record"->{if(u.id.equals("station_pc")){u.autoRecord=!u.autoRecord;if(u.autoRecord)AUTO_STATIONS.put(a.e().getBlockPos().asLong(),new AutoEntry(p.getUUID(),p.level().dimension().identifier().toString(),a.e().getBlockPos().asLong()));else AUTO_STATIONS.remove(a.e().getBlockPos().asLong());saveAutoRecord(p.level().getServer());}}
            case "speaker"->{Listen x=LISTEN.getOrDefault(id,new Listen(false,false));LISTEN.put(id,new Listen(x.enabled,!x.speaker));}
            case "record","reserve"->startJob(p,a,c.op().equals("reserve"));
            case "cancel"->{Job j=jobs(id).get(a.ref());if(j==null){u.status="当前设备没有进行中的录制或预约";}else{endJob(p,j,true,"已手动取消");saveReservations(p.level().getServer());reservationsDirty=false;}}
            case "decode"->{
                Recent result=RECENT.get(recentKey(id,a.ref()));
                if(result==null){u.status="当前设备没有待解码录制（已完成的录制会自动写入图库）";return;}
                if(FILE_BUSY.contains("save:"+result.capture.id)){u.status="该录制正在解码入库中，请稍候…";return;}
                save(result);
            }
            case "gallery"->{gallery(p,c.arg());return;}
            case "view"->view(p,c.arg());
        }
    }
    private static Images.Scan newScan(BlockPos pos,Orbits.Sat sat,long now){
        int lines=WxConfig.passLines;
        double rowSec=sat.geo()?WxConfig.geoScanSeconds/(double)lines:WxConfig.rowSeconds();
        return new Images.Scan(pos,now,sat.mode(),rowSec,sat.geo(),Orbits.orbitOf(sat.id()),sat.threshold(),Geo.latOf(pos.getZ()),Geo.lonOf(pos.getX()),lines);
    }
    private static void startJob(ServerPlayer p,At a,boolean later){
        var only=jobs(p.getUUID());var u=a.u();var l=p.level();var sat=Orbits.sat(index(u));long now=Orbits.now();
        if(only.containsKey(a.ref())||only.size()>=3||JOBS.values().stream().mapToInt(Map::size).sum()>=16){u.status="预约或录制槽已满";return;}
        String power=power(l,a);if(power!=null){u.status=power;return;}var tune=tune(u);var obs=Orbits.observerAt(a.e().getBlockPos());
        if(later){var pass=Orbits.pass(sat,now,obs);if(sat.geo()||sat.demo()||pass==null){u.status="无可用极轨过境预约";return;}
            only.put(a.ref(),new Job(p,a,sat.id(),tune,pass.rise(),pass.set(),Phase.SCHEDULED));u.status="已预约 "+Orbits.utc(pass.rise());saveReservations(l.getServer());return;}
        var lk=Reception.evaluate(l,a,sat,Orbits.look(sat,now,true,obs),tune);if(!lk.ok()){u.status=lk.reason();return;}
        var pass=Orbits.pass(sat,now,obs);long end=pass!=null&&pass.set()>now?Math.min(pass.set(),now+Math.max(30,Math.round(WxConfig.passLines*WxConfig.rowSeconds())+30)):now+(sat.geo()?WxConfig.geoScanSeconds+30:Math.round(WxConfig.passLines*WxConfig.rowSeconds())+30);
        var job=new Job(p,a,sat.id(),tune,now,end,Phase.RECORDING);job.scan=newScan(a.e().getBlockPos(),sat,now);only.put(a.ref(),job);u.status="录制中";
    }
    private static void sendStateIfViewing(ServerPlayer sp,Ref ref){
        if(sp==null)return;
        var a=current(sp,SESSIONS.get(sp.getUUID()));
        if(a!=null&&a.ref().equals(ref))state(sp,a,"state");
    }

    /** Single terminal path for every job end: removes job from maps first, enforces >=4-row rule, keeps retry handle on failure. */
    private static void endJob(ServerPlayer p,Job job,boolean partial,String reasonText){
        var owned=JOBS.get(job.owner);
        if(owned!=null){owned.remove(job.station,job);if(owned.isEmpty())JOBS.remove(job.owner,owned);}
        reservationsDirty=true;
        var scan=job.scan;
        At a=WxEntity.at(job.level,job.station);
        boolean pc=a!=null&&a.u()!=null&&a.u().id.equals("station_pc");
        var server=job.level.getServer();
        ServerPlayer ownerP=p!=null?p:server.getPlayerList().getPlayer(job.owner);
        int rows=scan==null?0:scan.row;
        if(!RecordingRules.canSave(rows)){
            String msg=reasonText!=null?reasonText+"（有效行 "+rows+"，不足 4 行未入库）":"录制结束：有效行不足（"+rows+" 行），未入库";
            if(pc){a.u().status=msg;a.e().sync();}
            job.scan=null;
            if(ownerP!=null){WxBlock.msg(ownerP,msg);sendStateIfViewing(ownerP,job.station);}
            return;
        }
        String note=partial?"部分扫描（"+rows+" 行）已自动解码入库":"录制完成，已自动解码入库";
        String slotKey=recentKey(job.owner,job.station);
        var rec=new Recent(job.owner,job.station,job.level,job.sat,job.tune,scan,note);
        RECENT.put(slotKey,rec);LATEST_SAVE.put(slotKey,scan.id);
        if(pc){a.u().status=partial?"录制中止：部分扫描自动解码入库中…":"录制结束：自动解码入库中…";a.e().sync();}
        if(ownerP!=null){
            if(reasonText!=null)WxBlock.msg(ownerP,reasonText+"；已录 "+rows+" 行正在自动解码入库");
            else if(p!=null)WxBlock.msg(ownerP,note);
            sendStateIfViewing(ownerP,job.station);
        }
        save(rec);
    }
    static void tick(MinecraftServer server){
        long now=Orbits.now(),nowMs=System.currentTimeMillis();int tick=server.getTickCount();
        var removed=new HashSet<Job>();
        // Pass 1: link & scheduling checks for all jobs (5-tick evaluation cadence once locked; power budget commit every 5 ticks).
        for(var owned:List.copyOf(JOBS.entrySet())){
            var player=server.getPlayerList().getPlayer(owned.getKey());
            for(var j:List.copyOf(owned.getValue().values())){
                if(j.phase==Phase.SCHEDULED&&now<RecordingRules.preHeatStartEpoch(j.rise,WxConfig.preAosSeconds))continue;
                var a=WxEntity.at(j.level,j.station);
                if(now>=j.set||(a==null&&j.phase!=Phase.SCHEDULED)){
                    removed.add(j);endJob(player,j,true,now>=j.set?"过境结束":"设备已断开或区块未加载");continue;
                }
                if(a==null)continue;
                var sat=Orbits.sat(j.sat);
                if(sat==null){removed.add(j);endJob(player,j,true,"轨道资料缺失");continue;}
                if(tick%5!=0&&j.checked&&j.phase==Phase.RECORDING)continue;
                var obs=Orbits.observerAt(j.station.pos());
                var lk=Reception.evaluate(j.level,a,sat,Orbits.look(sat,now,true,obs),j.tune);
                boolean powerOk=lk.budget()!=null&&lk.budget().commit(j.level);
                boolean healthy=lk.ok()&&powerOk;
                if(healthy){
                    boolean recovered=j.failSinceMs>=0;
                    j.checked=true;j.resumeFromOutage(nowMs);j.label="";j.snr=lk.snr();
                    if(j.phase==Phase.SCHEDULED){
                        j.phase=Phase.RECORDING;j.scan=newScan(a.e().getBlockPos(),sat,now);reservationsDirty=true;
                        a.u().status="已捕获信号，预约开始录制";a.e().setChanged();
                        sendStateIfViewing(player,j.station);
                    }else if(recovered&&(j.abnormalStatus(a.u().status))){
                        a.u().status="录制中";a.e().setChanged();sendStateIfViewing(player,j.station);
                    }
                    continue;
                }
                // Signal fade (SNR below threshold): once recording has started, keep sampling rows and let per-row FEC/APT model it.
                if(lk.signalFade()&&j.phase==Phase.RECORDING&&j.scan!=null){
                    j.checked=true;j.resumeFromOutage(nowMs);j.snr=lk.snr();
                    if(j.abnormalStatus(a.u().status)){a.u().status="录制中";a.e().setChanged();sendStateIfViewing(player,j.station);}
                    continue;
                }
                // Acquisition window for scheduled jobs (pre-heat through rise + grace): keep retrying without aborting.
                if(j.phase==Phase.SCHEDULED&&RecordingRules.withinAcquireGrace(now,j.rise,WxConfig.acquireGraceSeconds)){
                    j.snr=lk.snr();a.u().status=now<j.rise?"预约预热中（提前检查供电与链路）":"捕获卫星信号中（宽限窗口内）";continue;
                }
                // Hard failures during an active recording get a short grace window (transient dips tolerated), then abort cleanly.
                if(j.phase==Phase.RECORDING&&j.scan!=null){
                    if(j.failSinceMs<0)j.failSinceMs=nowMs;
                    String why=lk.ok()?"供电不足（电池电量或链路功率耗尽）":lk.reason();
                    if(nowMs-j.failSinceMs<RecordingRules.hardAbortGraceMs()){
                        j.snr=lk.snr();a.u().status="链路异常观察中："+why;continue;
                    }
                    removed.add(j);endJob(player,j,true,"已中止："+why);continue;
                }
                // Scheduled job past acquisition grace with no signal: abort cleanly and remove persisted reservation.
                String why=lk.ok()?"供电不足":lk.reason();
                removed.add(j);endJob(player,j,true,"已中止："+why);
            }
        }
        // Pass 2: advance due scan rows in a per-tick rotating order under one global CPU budget (fair across many jobs).
        var active=new ArrayList<Job>();
        for(var owned:JOBS.values())for(var j:owned.values())if(j.phase==Phase.RECORDING&&j.scan!=null&&!removed.contains(j)&&RecordingRules.advanceRowsDuringOutage(j.failSinceMs))active.add(j);
        if(!active.isEmpty()){
            long rr=rrCursor++;int offset=(int)Math.floorMod(rr,active.size());
            long deadline=System.nanoTime()+4_000_000L;
            for(int idx=0;idx<active.size();idx++){
                long rem=deadline-System.nanoTime();if(rem<=0)break;
                Job j=active.get((offset+idx)%active.size());
                var a=WxEntity.at(j.level,j.station);var sat=Orbits.sat(j.sat);if(a==null||sat==null)continue;
                var obs=Orbits.observerAt(j.station.pos());var tune=j.tune;
                Map<Long,Double> snrMemo=new HashMap<>();
                j.scan.advance(j.level,rowT->{
                    Double cached=snrMemo.get(rowT);if(cached!=null)return cached;
                    var rl=Reception.evaluate(j.level,a,sat,Orbits.look(sat,rowT,true,obs),tune);
                    double sn=RecordingRules.rowSnr(rl.ok(),rl.signalFade(),rl.snr());
                    if(snrMemo.size()<16)snrMemo.put(rowT,sn);
                    return sn;
                },rem);
                j.checked=true;
                if(j.scan.full()){
                    var geoSat=Orbits.sat(j.sat);
                    if(geoSat!=null&&geoSat.geo()&&j.frameCount<12){
                        String fk=recentKey(j.owner,j.station);
                        var fr=new Recent(j.owner,j.station,j.level,j.sat,j.tune,j.scan,"GEO 帧 "+(j.frameCount+1)+"/12 "+Orbits.utc(Orbits.now()));
                        RECENT.put(fk,fr);LATEST_SAVE.put(fk,j.scan.id);save(fr);
                        j.frameCount++;j.scan=newScan(a.e().getBlockPos(),geoSat,Orbits.now());
                        a.u().status="录制中 "+(j.frameCount)+"/12 帧";a.e().sync();
                    } else {var pl=server.getPlayerList().getPlayer(j.owner);endJob(pl,j,false,null);}
                }
            }
        }
        if(reservationsDirty){reservationsDirty=false;saveReservations(server);}
        if(tick%20==0){
            for(var s:List.copyOf(SESSIONS.entrySet())){
                var p=server.getPlayerList().getPlayer(s.getKey());if(p==null){SESSIONS.remove(s.getKey());continue;}
                if(s.getValue().catalog){if(WxParent.panel(p))list(p,false);else close(p);continue;}
                var a=current(p,s.getValue());if(a==null){Protocol.state(p,"closed",Map.of("why","离开设备或连接已失效"));close(p);continue;}
                if(a.u().id.equals("station_pc")){
                    String why=power(p.level(),a);if(why!=null){Protocol.state(p,"closed",Map.of("why",why));close(p);continue;}
                    if(!jobs(p.getUUID()).containsKey(a.ref())){var b=new Wiring.Budget();if(b.add(p.level(),a,60))b.commit(p.level());}
                }
                state(p,a,"state");
            }
        }
        if(tick%4==0) livePush(server,tick,now);
        if(tick%2==0) monitoring(server,tick,now);
        if(tick%100==0) autoTick(server);
    }
    /** Auto-record: find and start the next LEO pass within the capture window for each registered auto station. */
    private static void autoTick(MinecraftServer server){
        long now=Orbits.now();
        for(var entry:List.copyOf(AUTO_STATIONS.values())){
            var level=server.getLevel(ResourceKey.create(Registries.DIMENSION,Identifier.parse(entry.dimension())));
            if(level==null)continue;
            var pos=BlockPos.of(entry.pos());
            if(!level.isLoaded(pos))continue;
            if(!(level.getBlockEntity(pos) instanceof WxEntity e)||e.units[MAIN]==null||!e.units[MAIN].autoRecord||!e.units[MAIN].id.equals("station_pc")){
                AUTO_STATIONS.remove(entry.pos());saveAutoRecord(server);continue;
            }
            var ref=new Ref(pos,MAIN,e.units[MAIN].serial);
            if(JOBS.values().stream().anyMatch(m->m.containsKey(ref)))continue;
            if(JOBS.values().stream().mapToInt(Map::size).sum()>=16)continue;
            var ownedMap=JOBS.get(entry.owner());if(ownedMap!=null&&ownedMap.size()>=3)continue;
            var obs=Orbits.observerAt(pos);
            Orbits.Sat best=null;Orbit.Pass bestPass=null;
            for(var sat:Orbits.CATALOG){
                if(sat.geo()||sat.demo())continue;
                // Non-blocking cache lookup: on a 6-hour bucket rollover the first pass computation for
                // 42 satellites used to run synchronously on the server thread (~0.5-1 s hitch); the
                // async fill returns null here and the next 5 s cycle picks it up.
                var pass=Orbits.cachedPass(sat,now,obs);
                if(pass==null)continue;
                if(pass.rise()-now>WxConfig.preAosSeconds+WxConfig.acquireGraceSeconds)continue;
                if(bestPass==null||pass.rise()<bestPass.rise()){best=sat;bestPass=pass;}
            }
            if(best==null)continue;
            var u=e.units[MAIN];
            u.target=best.id();u.hz=best.hz();u.rate=best.width()>600_000?2_560_000:1_024_000;u.polar=best.polar();
            jobs(entry.owner()).put(ref,new Job(entry.owner(),level,ref,best.id(),tune(u),bestPass.rise(),bestPass.set(),Phase.SCHEDULED));
            u.status="自动预约 "+best.name()+" "+Orbits.utc(bestPass.rise());e.sync();
            reservationsDirty=true;
        }
    }

    private static void saveAutoRecord(MinecraftServer server){
        var list=List.copyOf(AUTO_STATIONS.values());
        FILES.submit(()->{
            try{
                var dir=server.getWorldPath(LevelResource.ROOT).resolve("data");
                java.nio.file.Files.createDirectories(dir);
                var arr=new com.google.gson.JsonArray();
                for(var e:list){var o=new com.google.gson.JsonObject();o.addProperty("owner",e.owner().toString());o.addProperty("dim",e.dimension());o.addProperty("pos",e.pos());arr.add(o);}
                java.nio.file.Files.writeString(dir.resolve("hamradio-wxsat-autorecord.json"),Protocol.JSON.toJson(arr));
            }catch(Exception ignored){}
        });
    }
    private static void loadAutoRecord(MinecraftServer server){
        try{
            var file=server.getWorldPath(LevelResource.ROOT).resolve("data/hamradio-wxsat-autorecord.json");
            if(!java.nio.file.Files.isRegularFile(file))return;
            var arr=Protocol.JSON.fromJson(java.nio.file.Files.readString(file),com.google.gson.JsonArray.class);
            for(var el:arr){
                if(!el.isJsonObject())continue;
                var o=el.getAsJsonObject();
                try{AUTO_STATIONS.put(o.get("pos").getAsLong(),new AutoEntry(UUID.fromString(o.get("owner").getAsString()),o.get("dim").getAsString(),o.get("pos").getAsLong()));}catch(Exception ignored){}
            }
        }catch(Exception ignored){}
    }

    private static void monitoring(MinecraftServer server,int tick,long now){
        int served=0;for(var en:LISTEN.entrySet()){
            if(served>=8||!en.getValue().enabled)continue;var p=server.getPlayerList().getPlayer(en.getKey());if(p==null)continue;var a=current(p,SESSIONS.get(en.getKey()));if(a==null||!a.u().id.equals("station_pc"))continue;
            var job=jobs(en.getKey()).get(a.ref());var sat=Orbits.sat(job==null?index(a.u()):job.sat);var settings=job==null?tune(a.u()):job.tune;
            var lk=Reception.evaluate(p.level(),a,sat,Orbits.look(sat,now,true,Orbits.observerAt(a.e().getBlockPos())),settings);
            boolean phones=p.getMainHandItem().is(WxMod.ITEMS.get("headphones"))||p.getOffhandItem().is(WxMod.ITEMS.get("headphones"));
            var speaker=Wiring.peer(p.level(),a,4);var listen=en.getValue();
            boolean out=listen.speaker&&speaker!=null&&speaker.u().id.equals("speaker")&&speaker.u().enabled&&!speaker.u().failed&&Signal.audible(lk.budget()!=null,lk.snr(),speaker.u().squelch);
            boolean priv=phones&&Signal.audible(lk.budget()!=null,lk.snr(),a.u().squelch);
            if(!priv&&!out)continue;if(out){var b=new Wiring.Budget();out=b.add(p.level(),speaker,5)&&(tick%10!=0||b.commit(p.level()));}if(!priv&&!out)continue;
            served++;byte[] buffer=new byte[1920];int bits=job==null||job.scan==null?tick:job.scan.sample;
            for(int i=0;i<2;i++){var samples=Signal.sample(sat.mode(),tick*101L+i,lk.snr(),lk.error(),settings.rate(),settings.gain(),bits);System.arraycopy(samples.pcm(),0,buffer,i*960,960);}
            if(priv)Protocol.audio(p,buffer,65);
            if(out){var pos=Vec3.atCenterOf(speaker.e().getBlockPos());for(var q:p.level().players()){
                double dist=q.position().distanceTo(pos);if(dist<16&&(!priv||q!=p))Protocol.audio(q,buffer,(int)(speaker.u().volume*(1-dist/16)));}}
        }
    }
    private static void state(ServerPlayer p,At a,String op){
        var u=a.u();var ports=new ArrayList<Map<String,Object>>();
        for(int i=0;i<u.model().ports().size();i++){
            var port=Wiring.port(a,i);var cable=u.links.get(i);ports.add(Map.of("index",i,"label",port.label(),"type",port.plug(),"link",cable==null?"":cable.peer().pos().toShortString()+" / "+cable.length()+" 格","adapter",u.adapters.getOrDefault(i,"")));
        }
        var data=new LinkedHashMap<String,Object>();data.put("id",u.id);data.put("title",u.model().zh());data.put("status",u.status);data.put("az",u.az);data.put("el",u.el);data.put("target",u.target);data.put("power",Optional.ofNullable(power(p.level(),a)).orElse("正常"));data.put("enabled",u.enabled);data.put("ports",ports);data.put("setting",u.setting);data.put("volume",u.volume);data.put("squelch",u.squelch);data.put("feed",u.feed);data.put("fault",u.failed);
        if(u.model().antenna()){
            var mount=Reception.rotator(p.level(),a.e());double az=mount==null?u.az:mount.u().az,el=mount==null?u.el:mount.u().el;data.put("az",az);data.put("el",el);
            long tuneHz=u.hz>0?u.hz:(long)((u.model().lowMHz()+u.model().highMHz())*500_000L);
            double swr=Reception.estimatedSwr(u.model(),tuneHz);
            data.put("antenna",String.format(Locale.ROOT,"%.0f–%.0f MHz · %s · %.1f dBi · 估算 SWR %.2f · %s",u.model().lowMHz(),u.model().highMHz(),u.model().polar(),u.model().gain(),swr,Reception.clear(p.level(),a.e(),az,Math.max(4,el))?"净空通过":"遮挡或前方未加载"));
        }
        if(u.id.equals("station_pc")){
            var j=jobs(p.getUUID()).get(a.ref());var sat=Orbits.sat(j==null?index(u):j.sat);var settings=j==null?tune(u):j.tune;long now=Orbits.now();var lk=Reception.evaluate(p.level(),a,sat,Orbits.look(sat,now,true,Orbits.observerAt(a.e().getBlockPos())),settings);
            data.put("sat",sat.name());data.put("satId",sat.id());data.put("mode",sat.mode());data.put("hz",settings.hz());data.put("rate",settings.rate());data.put("gain",settings.gain());data.put("polar",settings.polar());data.put("sdr",settings.sdr());
            data.put("satStatus",sat.status());data.put("satOperator",sat.operator());data.put("satNote",sat.note());data.put("satBand",Orbits.band(sat));
            data.put("satGeo",sat.geo());data.put("satDemo",sat.demo());data.put("satWidth",sat.width());data.put("satThreshold",sat.threshold());
            data.put("siteLat",Geo.latOf(a.e().getBlockPos().getZ()));data.put("siteLon",Geo.lonOf(a.e().getBlockPos().getX()));
            data.put("orbitSource",Orbits.source());data.put("orbitOnline",Orbits.online());
            data.put("passLines",WxConfig.passLines);data.put("rowSeconds",WxConfig.rowSeconds());data.put("geoScanSeconds",WxConfig.geoScanSeconds);data.put("preAosSeconds",WxConfig.preAosSeconds);
            data.put("snr",lk.snr());data.put("doppler",lk.doppler());data.put("nf",lk.noise());data.put("reason",lk.ok()?"可接收（游戏模拟）":lk.reason());data.put("chain",lk.lines().stream().limit(30).toList());
            int jobRows=j!=null&&j.scan!=null?j.scan.row:0,totalRows=j!=null&&j.scan!=null?j.scan.rows():0;
            data.put("job",j==null?"":j.phase==Phase.SCHEDULED?(now<RecordingRules.preHeatStartEpoch(j.rise,WxConfig.preAosSeconds)?"预约 "+Orbits.utc(j.rise):"预约预热中 "+Orbits.utc(j.rise)+" 升起"):"录制中 "+jobRows+"/"+totalRows+" 行 · 丢行 "+(j!=null&&j.scan!=null?j.scan.bad:0));
            data.put("jobPhase",j==null?"":j.phase.name());data.put("jobRows",jobRows);data.put("jobTotal",totalRows);
            data.put("jobBad",j!=null&&j.scan!=null?j.scan.bad:0);
            data.put("jobSat",j!=null?j.sat:sat.id());data.put("jobRise",j!=null?j.rise:0L);data.put("jobSet",j!=null?j.set:0L);
            data.put("scanStage",j!=null&&j.scan!=null?j.scan.lastStage:Orbits.scheduleNote(sat,now));
            data.put("lineSeconds",sat.geo()?WxConfig.geoScanSeconds/(double)WxConfig.passLines:WxConfig.rowSeconds());
            if(j!=null&&j.scan!=null){
                var sc=j.scan;
                data.put("scRsCorrected",sc.rsCorrected);data.put("scRsUncorrected",sc.rsUncorrected);data.put("scSegOk",sc.segOk);data.put("scSegLost",sc.segLost);
                data.put("lrptLock",sc.lrptLock);data.put("lrptBer",sc.lrptBer);data.put("lrptCorr",sc.lrptCorr);data.put("lrptRs",sc.lrptRs);
                if(sc.lrptConst.length>0)data.put("lrptConst",Base64.getEncoder().encodeToString(sc.lrptConst));
                if("state".equals(op)||"open".equals(op)){
                    var th=Images.liveThumb(sc,64,28);
                    if(th!=null){var tm=new LinkedHashMap<String,Object>();tm.put("w",th.w());tm.put("h",th.h());tm.put("rgb",Base64.getEncoder().encodeToString(th.rgb()));data.put("thumb",tm);}
                }
            }
            data.put("autoRec",u.autoRecord);data.put("listen",LISTEN.getOrDefault(p.getUUID(),new Listen(false,false)));data.put("pending",RECENT.containsKey(recentKey(p.getUUID(),a.ref())));
            data.put("spectrum",Base64.getEncoder().encodeToString(Signal.sample(sat.mode(),now*113+p.level().getGameTime(),lk.snr(),lk.error(),settings.rate(),settings.gain(),j==null||j.scan==null?37:j.scan.sample).spectrum()));
            if("state".equals(op)||"open".equals(op))LAST_METRICS.put(p.getUUID(),new LiveMetrics(sat.id(),lk.snr(),lk.error(),settings.hz(),lk.doppler(),settings.rate(),settings.gain(),now));
        }Protocol.state(p,op,data);
    }

    /** Lightweight 5 Hz update for the SatDump workbench: waterfall spectrum + live decoding stats/constellation. */
    private static void livePush(MinecraftServer server,int tick,long now){
        for(var en:List.copyOf(SESSIONS.entrySet())){
            var s=en.getValue();if(s.catalog)continue;
            var p=server.getPlayerList().getPlayer(en.getKey());if(p==null)continue;
            var lm=LAST_METRICS.get(en.getKey());if(lm==null)continue;
            var a=current(p,s);if(a==null||!a.u().id.equals("station_pc"))continue;
            var sat=Orbits.sat(lm.satId());if(sat==null)continue;
            var job=jobs(en.getKey()).get(a.ref());
            int bits=job==null||job.scan==null?tick:job.scan.sample;
            var spec=Signal.sample(sat.mode(),now*113+tick,lm.snr(),lm.error(),lm.rate(),lm.gain(),bits).spectrum();
            var m=new LinkedHashMap<String,Object>();
            m.put("spec",Base64.getEncoder().encodeToString(spec));m.put("snr",lm.snr());m.put("doppler",lm.doppler());m.put("hz",lm.hz());
            if(job!=null&&job.scan!=null){
                var sc=job.scan;
                m.put("rows",sc.row);m.put("total",sc.rows());m.put("bad",sc.bad);m.put("stage",sc.lastStage);m.put("phase",job.phase.name());
                m.put("scRsCorrected",sc.rsCorrected);m.put("scRsUncorrected",sc.rsUncorrected);m.put("scSegOk",sc.segOk);m.put("scSegLost",sc.segLost);
                m.put("lrptLock",sc.lrptLock);m.put("lrptBer",sc.lrptBer);m.put("lrptCorr",sc.lrptCorr);m.put("lrptRs",sc.lrptRs);
                if(sc.lrptConst.length>0)m.put("lrptConst",Base64.getEncoder().encodeToString(sc.lrptConst));
            }
            Protocol.state(p,"live",m);
        }
    }
    private static void save(Recent result){
        String busyKey="save:"+result.capture.id,slotKey=recentKey(result.owner,result.ref);
        if(!FILE_BUSY.add(busyKey))return;
        LATEST_SAVE.put(slotKey,result.capture.id);
        var server=result.level.getServer();
        try{
            FILES.submit(()->{
                boolean ok=false;
                try{
                    var sat=Orbits.sat(result.sat);
                    var product=result.capture.decode(sat!=null?sat.name():"卫星 "+result.sat);
                    // Write all full-resolution PNG views first; commit metadata JSON last so cards always have complete files.
                    boolean pngOk=result.capture.writeAllPngs(Images.gallery(server,result.owner),product.id());
                    ok=pngOk&&Images.save(server,result.owner,product);
                }catch(Exception|LinkageError ex){System.err.println("[HamRadio-wxsat] 自动解码/写入图库失败："+ex);}
                final boolean okF=ok;
                Runnable done=()->{
                    try{
                        String msg=okF?result.note:"图库写入失败，可在本机点「解码」重试";
                        if(okF)RECENT.remove(slotKey,result);
                        boolean latest=result.capture.id.equals(LATEST_SAVE.get(slotKey));
                        var active=JOBS.getOrDefault(result.owner,Map.of()).get(result.ref);
                        boolean recNow=active!=null&&active.phase==Phase.RECORDING&&active.scan!=null;
                        boolean mayStatus=RecordingRules.mayUpdateStatus(latest,recNow);
                        At cur=WxEntity.at(result.level,result.ref);
                        if(mayStatus&&cur!=null&&cur.u()!=null&&cur.u().id.equals("station_pc")){cur.u().status=msg;cur.e().setChanged();}
                        var sp=server.getPlayerList().getPlayer(result.owner);
                        if(sp!=null){
                            if((okF&&latest&&!recNow)||(!okF&&latest))WxBlock.msg(sp,msg);
                            else if(okF&&!latest)WxBlock.msg(sp,"此前录制的一份卫星图像已解码写入图库");
                            Session sess=SESSIONS.get(result.owner);
                            if(sess!=null&&!sess.catalog&&sess.ref.equals(result.ref)&&cur!=null&&mayStatus)state(sp,cur,"state");
                        }
                    }finally{FILE_BUSY.remove(busyKey);}
                };
                try{server.execute(done);}catch(Exception ex){FILE_BUSY.remove(busyKey);}
            });
        }catch(Exception ex){FILE_BUSY.remove(busyKey);}
    }
    private static void gallery(ServerPlayer p,String arg){
        var id=p.getUUID();var server=p.level().getServer();String bk="gallery:"+id;if(!FILE_BUSY.add(bk))return;
        int page=0;try{if(arg!=null&&!arg.isBlank())page=Integer.parseInt(arg.trim());}catch(NumberFormatException ignored){}
        final int wantPage=Math.max(0,page);
        try{
            FILES.submit(()->{
                Images.GalleryPage gp;
                try{gp=Images.galleryPage(server,id,wantPage);}catch(Exception ex){gp=new Images.GalleryPage(List.of(),0,1,0);}
                final var out=gp;
                try{server.execute(()->{
                    try{
                        if(server.getPlayerList().getPlayer(id)==p){
                            var m=new LinkedHashMap<String,Object>();m.put("images",out.cards());m.put("page",out.page());m.put("pages",out.pages());m.put("total",out.total());
                            Protocol.state(p,"gallery",m);
                        }
                    }finally{FILE_BUSY.remove(bk);}
                });}catch(Exception ex){FILE_BUSY.remove(bk);}
            });
        }catch(Exception ex){FILE_BUSY.remove(bk);}
    }
    /** Read-only preview transfer: no shared-state lock needed, so rapid clicks never drop or cross-release locks. */
    private static void view(ServerPlayer p,String name){
        var id=p.getUUID();var server=p.level().getServer();
        final String token=name==null?"":name.trim();
        try{
            FILES.submit(()->{
                Images.Product image=null;String metaJson=null;List<byte[]> parts=List.of();String err=null;
                try{
                    image=Images.get(server,id,token);
                    if(image==null)err="未找到该图像或文件已损坏";
                    else{
                        byte[] packed=ImageTransfer.pack(image.visible(),image.infrared(),image.land(),image.cloud());
                        parts=ImageTransfer.split(packed);
                        var im=image.meta();
                        if(Protocol.JSON.toJson(im).length()>ImageTransfer.MAX_META_CHARS-64){
                            String fec=im.fecInfo()!=null&&im.fecInfo().length()>600?im.fecInfo().substring(0,600):im.fecInfo();
                            im=new Images.ImageMeta(im.id(),im.sat(),im.utc(),im.missingRows(),im.missingPixels(),im.downlink(),fec,im.width(),im.height(),im.metresPerPixelX(),im.metresPerPixelY(),im.dropped(),im.night(),im.rawLength(),im.georef());
                        }
                        metaJson=Protocol.JSON.toJson(im);
                    }
                }catch(Exception ex){image=null;err="图像打包失败："+ex.getClass().getSimpleName();}
                final var prod=image;final var mj=metaJson;final var list=parts;final String msg=err;
                try{
                    server.execute(()->{
                        try{
                            if(server.getPlayerList().getPlayer(id)!=p)return;
                            if(prod==null){WxBlock.msg(p,msg!=null?msg:"未找到该图像");return;}
                            String transfer=prod.id()+":"+java.util.UUID.randomUUID().toString().substring(0,8);
                            int total=list.size();
                            for(int i=0;i<total;i++){
                                if(!ServerPlayNetworking.canSend(p,Protocol.ImageChunk.TYPE))break;
                                ServerPlayNetworking.send(p,new Protocol.ImageChunk(transfer,mj,i,total,list.get(i)));
                            }
                        }catch(RuntimeException ex){System.err.println("[HamRadio-wxsat] 发送图库图像失败："+ex);}
                    });
                }catch(Exception ex){System.err.println("[HamRadio-wxsat] 图库图像调度失败："+ex);}
            });
        }catch(Exception ex){System.err.println("[HamRadio-wxsat] 图库任务提交失败："+ex);}
    }
    static void move(ServerLevel l,WxEntity e){
        var u=e.units[MAIN];if(u==null)return;long t=l.getGameTime();
        if(u.id.equals("rotator")&&u.target!=0){
            var sat=Orbits.sat(u.target);var look=sat==null?null:Orbits.look(sat,Orbits.now(),true,Orbits.observerAt(e.getBlockPos()));var above=e.getBlockPos().above();
            WxEntity ant=l.hasChunkAt(above)&&l.getBlockEntity(above) instanceof WxEntity a&&a.units[MAIN]!=null&&a.units[MAIN].model().antenna()?a:null;
            String fail=look==null?"轨道无效，停止跟踪":look.el()<=0?"已落地平线，停止跟踪":ant==null?"上方未装天线":u.failed||!u.enabled?"云台关闭或损坏":null;
            if(fail==null&&(sat.hz()/1e6<ant.units[MAIN].model().lowMHz()||sat.hz()/1e6>ant.units[MAIN].model().highMHz()))fail="跟踪目标与天线频段不匹配";
            double az=u.az,el=u.el;boolean holding=fail==null&&look.el()<WxConfig.rotatorMinEl;
            if(fail==null&&!holding&&!Reception.clear(l,ant,look.az(),Math.max(look.el(),1)))fail="受遮挡，停止跟踪";
            if(holding){
                var budget=new Wiring.Budget();if(!budget.add(l,new At(e,MAIN,u),20)||!budget.commit(l))fail="无供电，停止跟踪";
            }else if(fail==null){
                // move() runs every 5 ticks (0.25 s); slew rate limited by mechanical axis speed.
                double step=WxConfig.rotatorSpeedDegS*0.25;
                double delta=Math.IEEEremainder(look.az()-az,360),pan=Math.clamp(delta,-step,step),tilt=Math.clamp(look.el()-el,-step,step);
                double nAz=normalize(az+pan),nEl=Math.clamp(el+tilt,0,90);
                if(!Reception.rotationClear(l,ant,nAz,nEl)||!Reception.rotationClear(l,ant,normalize(az+pan*.5),Math.clamp(el+tilt*.5,0,90)))fail="转动受阻，停止跟踪";
                else {
                    var budget=new Wiring.Budget();if(!budget.add(l,new At(e,MAIN,u),Math.abs(pan)<1e-4&&Math.abs(tilt)<1e-4?20:60)||!budget.commit(l))fail="无供电，停止跟踪";
                    else{
                        az=nAz;el=nEl;
                        if(WxConfig.windJitter&&(l.isRaining()||l.isThundering())){
                            double amp=l.isThundering()?1.1:0.45,sec=t*0.05;
                            az=normalize(az+amp*Math.sin(sec*1.9));el=Math.clamp(el+amp*0.5*Math.sin(sec*2.7+1.1),0,90);
                        }
                    }
                }
            }
            if(fail!=null){u.status=fail;u.target=0;e.sync();}
            else if(holding){u.status="低于最低跟踪仰角 "+WxConfig.rotatorMinEl+"°，悬停等待（目标 "+sat.name()+"）";e.sync();}
            else{u.status="跟踪 "+sat.name();u.az=az;u.el=el;ant.units[MAIN].az=az;ant.units[MAIN].el=el;ant.sync();e.sync();}
        }
        if(l.isThundering()&&t%100==0&&u.id.equals("mast_box")&&!u.failed&&l.canSeeSky(e.getBlockPos().above())){
            var at=new At(e,MAIN,u);var first=Wiring.peer(l,at,1);boolean safe=Reception.grounded(l,at)&&first!=null&&first.u().id.equals("lightning_arrestor")&&Reception.grounded(l,first);
            if(l.getRandom().nextInt(safe?1200:140)==0){u.failed=true;u.status="雷暴故障：检查接地与避雷器";e.sync();}
        }
    }
    private Station(){}
}

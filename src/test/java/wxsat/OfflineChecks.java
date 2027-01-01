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
import java.time.Instant;
import java.awt.image.BufferedImage;
import java.io.*;
import javax.imageio.ImageIO;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import radio.orbit.Orbit;
import static wxsat.Catalog.*;

/** No loader or game process is started. Check numerical inputs and the same validation rules used by devices. */
public final class OfflineChecks {
    static int checks;
    static void t(boolean b,String why){checks++;if(!b)throw new AssertionError(why);}
    static void same(Object a,Object b){t(Objects.equals(a,b),a+" != "+b);}
    private static Port port(String id,int i){return MODELS.get(id).ports().get(i);}
    private static void edge(String a,int i,String b,int j,String line,int n){same(Wiring.plan(port(a,i),port(b,j),line,n,false,false,true),"");}
    private static String checksum(String s){int sum=0;for(char c:s.toCharArray())if(c>='0'&&c<='9')sum+=c-'0';else if(c=='-')sum++;return s+sum%10;}
    static void orbit(){
        long start=Instant.parse("2025-06-03T12:00:00Z").getEpochSecond();
        var observer=new Orbit.Observer(39.9042,116.4074,.044);
        // Synthetic validated elements exercise SGP4 without a network call, not a predicted real pass.
        Orbit polar=Orbit.omm(57166,Instant.ofEpochSecond(start),14.21,.0011,98.6,84,73,195,0,0,0);
        t(polar.fresh(start)&&!polar.fresh(start+8*86400L),"freshness boundary");
        var list=polar.passes(start,observer);t(!list.isEmpty(),"synthetic orbit has a pass");var pass=list.getFirst();
        t(pass.rise()<pass.peak()&&pass.peak()<pass.set()&&pass.max()>0,"pass monotonicity");
        var look=Orbits.look(polar,observer,137_900_000L,pass.peak());t(look!=null&&look.km()>400&&look.km()<6000&&look.el()>0,"pass geometry");
        var l1=Orbits.look(polar,observer,137_900_000L,pass.rise()+2);var l2=Orbits.look(polar,observer,137_900_000L,pass.set()-2);
        t(l1.doppler()>0&&l2.doppler()<0,"approach/recede Doppler signs");
        Orbit geo=Orbit.omm(60133,Instant.ofEpochSecond(start),1.0027,.00002,.02,95,2,151,0,0,0);
        var a=geo.look(start,observer);var b=geo.look(start+600,observer);t(a!=null&&b!=null&&Math.abs(a.az()-b.az())<.2,"geostationary pointing");
        String x=checksum("1 57166U 23091A   25154.50000000  .00000000  00000-0  00000-0 0  999");
        String y=checksum("2 57166  98.6000  84.0000 0011000  73.0000 195.0000 14.21000000    1");
        t(Orbits.parse("DEMO\n"+x+"\n"+y,57166,start)!=null,"offline TLE cache");
        t(Orbits.parse(x+"\n"+y,57165,start)==null&&Orbits.parse(x+"\n"+y,57166,start+9*86400)==null,"reject wrong ID and stale elements");
    }
    static void cycloneAndProducts(){
        // Tropical cyclone: deterministic output for same UTC
        long utc = 1_767_225_600L;
        var c1 = Earth.cyclones(utc);
        var c2 = Earth.cyclones(utc);
        t(c1.size() == c2.size(), "cyclone list deterministic size");
        for (int i = 0; i < c1.size(); i++) t(c1.get(i).lat() == c2.get(i).lat() && c1.get(i).lon() == c2.get(i).lon(), "cyclone " + i + " deterministic position");
        // Cyclone cloud: eyewall should produce more cloud than the eye center
        for (var tc : c1) {
            if (tc.eyeKm() <= 0) continue;
            double eye = Earth.cloudModel(tc.lat(), tc.lon(), utc, 0, 0).cover();
            double offsetLat = tc.lat() + tc.eyeKm() / 111.0;
            double wall = Earth.cloudModel(offsetLat, tc.lon(), utc, 0, 0).cover();
            t(wall >= eye || eye < 0.3, "cyclone eyewall >= eye cloud: eye=" + eye + " wall=" + wall);
        }
        // Cyclone cloud model produces valid values
        var cm = Earth.cloudModel(15, 120, utc, 0, 0);
        t(cm.cover() >= 0 && cm.cover() <= 1, "cyclone-region cloud cover in [0,1]: " + cm.cover());
        // SST mode (5): warm pixel should be reddish, cold pixel bluish/white
        int hot = Render.pixel(5, 200, 40, 1, 0, false, false, 0, 0, 100, 100, false, 0);
        int cold = Render.pixel(5, 200, 220, 1, 0, false, false, 0, 0, 100, 100, false, 0);
        int hotR = (hot >> 16) & 255, coldB = cold & 255;
        t(hotR > 150, "SST hot pixel has high red: " + hotR);
        t(coldB > 100, "SST cold pixel has high blue: " + coldB);
        // NDVI mode (6): vegetation mat=4 gives greenish, water mat=1 gives bluish
        int veg = Render.pixel(6, 100, 100, 4, 0, false, false, 0, 0, 100, 100, false, 0);
        int wat = Render.pixel(6, 180, 100, 1, 0, false, false, 0, 0, 100, 100, false, 0);
        int vegG = (veg >> 8) & 255, watB = wat & 255;
        t(vegG > 80, "NDVI vegetation has green: " + vegG);
        t(watB > 80, "NDVI water has blue: " + watB);
        t(watB > vegG, "NDVI water bluer than vegetation");
        // MODES has 7 entries
    }

    static void circuits(){
        same(MODELS.size(),47);same(MODELS.values().stream().filter(Model::antenna).count(),15L);
        // Indoor QFH: mast box and bias tee; adapters at either N hardline end are tested independently.
        edge("qfh",0,"mast_box",0,"coax",3);edge("inline_bias",1,"sdr_dongle",0,"coax",1);
        var n=Wiring.plug("sma_n_adapter","SMA");same(n,"N");same(Wiring.plug("n_sma_adapter","N"),"SMA");
        same(Wiring.plan(rf("out",n,OUT),rf("in",n,IN),"hardline_reel",20,false,false,true),"");
        // Tower: local RF followed by USB followed by network. GEO: dedicated N feedline.
        edge("sdr_node",1,"sbc",0,"usb_cable",5);edge("sbc",2,"station_pc",2,"lan_cable",60);edge("dish_fixed",0,"sdr_node",0,"hardline_reel",10);
        edge("station_pc",4,"speaker",0,"audio_cable",3);
        t(!Wiring.plan(port("qfh",0),port("sdr_node",0),"coax",1,false,false,true).isEmpty(),"connector mismatch");
        t(!Wiring.plan(port("station_pc",0),port("sbc",2),"usb_cable",4,false,false,true).isEmpty(),"medium mismatch");
        // No hard length caps any more: physics (loss / long digital runs) is the only limit.
        same(Wiring.plan(port("sdr_node",1),port("sbc",1),"usb_cable",600,false,false,true),"");
        same(Wiring.plan(port("qfh",0),port("mast_box",0),"coax",240,false,false,true),"");
        var longUsb=new WxEntity.Link(new WxEntity.Ref(BlockPos.ZERO,0,java.util.UUID.randomUUID()),0,"usb_cable",65,0);
        t(Wiring.digital(longUsb)>0&&Wiring.digital(new WxEntity.Link(longUsb.peer(),0,"usb_cable",4,0))==0,"long digital runs pay, short ones do not");
        same(Wiring.plan(port("qfh",0),port("mast_box",0),"coax",2,true,false,true),"端口已占用");
        same(Wiring.plan(port("qfh",0),port("mast_box",0),"coax",2,false,true,true),"会形成环路");
        t(!Wiring.plan(port("dish_fixed",0),port("sdr_node",0),"hardline_reel",20,false,false,false).isEmpty(),"support required");
        t(Reception.polarLoss("LHCP","RHCP")>Reception.polarLoss("LINEAR","RHCP"),"polarization penalty");
        t(Reception.noiseFactor(1.2,100,2)<Reception.noiseFactor(1.2,.5,2),"gain before loss improves cascade noise factor");
        t(Reception.alignment(360,45,new Orbits.Look(0,45,700,0,0))<.001,"mount wraps azimuth correctly");
        t(MODELS.values().stream().filter(Model::compact).count()==10,"compact device inventory");
    }
    static void signal() throws Exception {
        byte[] a=new byte[Signal.SIZE],b=new byte[Signal.SIZE],c=new byte[Signal.SIZE];Arrays.fill(a,(byte)120);Arrays.fill(b,(byte)145);a[0]=Signal.MISSING;
        var frame=Signal.encode(0,a,b,c);t(Signal.valid(frame),"recorded frame accepts checksum");t(Signal.transmit(frame,-100,2)==null,"no signal drops line");
        var copy=a.clone();copy[2]++;t(!Signal.valid(new Signal.Frame(0,copy,b,c,frame.check())),"decoder rejects corrupted frame");
        var q=new Reservations.Request(UUID.randomUUID(),"minecraft:overworld",0,UUID.randomUUID(),57166,new Reception.Tune(137900000,1024000,24,"RHCP",false,true,0),100,220);
        t(Reservations.eligible(q,105)&&!Reservations.eligible(q,221),"past reservations never restart");
        t(!Signal.audible(true,2,5)&&Signal.audible(true,5,5)&&!Signal.audible(false,9,5),"squelch gate");
        // Front-end off-band blocking and inline_bpf frequency-selective suppression.
        t(Math.abs(Blocking.bpfGainDb(137_900_000L,137_900_000L,3_000_000)+0.9)<1e-6,"BPF passband insertion loss is ~0.9 dB at centre");
        t(Blocking.bpfGainDb(145_850_000L,137_900_000L,3_000_000)<-35,"BPF suppresses an 8 MHz-offset strong interferer by >35 dB");
        double unfiltered=Blocking.snrPenalty(new double[]{-18,-30}),filtered=Blocking.snrPenalty(new double[]{-60,-72});
        t(unfiltered>15.0&&filtered==0.0,"strong off-band signal desenses front-end until filtered/attenuated below threshold");
        t(Blocking.snrPenalty(new double[0])==0,"no interferers means zero blocking penalty");
        // Auto-import scheduling and per-device pending slot isolation (item 3).
        t(RecordingRules.preHeatStartEpoch(10_000L,30)==9_970L,"pre-AOS warm-up starts 30 s before nominal rise");
        t(RecordingRules.preHeatStartEpoch(10_000L,500)==9_950L,"pre-AOS warm-up clamped to 50 s so it cannot exhaust the 60 s row window");
        t(RecordingRules.withinAcquireGrace(10_100L,10_000L,150)&&!RecordingRules.withinAcquireGrace(10_151L,10_000L,150),"acquisition grace covers post-rise horizon clearing window");
        String kA=RecordingRules.pendingSlotKey("player-1",100L,"unit-A",0), kB=RecordingRules.pendingSlotKey("player-1",200L,"unit-B",0);
        t(!kA.equals(kB),"simultaneous scheduled jobs for the same owner use distinct per-device slots");
        java.util.Map<String,String> slots=new java.util.HashMap<>();slots.put(kA,"scanA");slots.put(kB,"scanB");
        t(slots.size()==2&&"scanA".equals(slots.get(kA)),"inserting second device recording does not overwrite first device's pending scan");

        for(String mode:List.of("APT","LRPT","HRIT")){var s=Signal.sample(mode,23,12,0,1_024_000,24,5);same(s.spectrum().length,64);same(s.pcm().length,960);}
        var sp0=Signal.sample("APT",23,20,0,1_024_000,24,5).spectrum();var sp1=Signal.sample("APT",23,20,250_000,1_024_000,24,5).spectrum();
        t(!Arrays.equals(sp0,sp1),"spectrum reacts to carrier offset");
        // Median-based normalisation: a strong carrier reaches full scale while an unlinked receiver
        // (pure noise) keeps a calm floor instead of a full-height dancing wall.
        var strong=Signal.sample("APT",7,26,0,1_024_000,24,5).spectrum();
        int peak=0;for(int i=0;i<strong.length;i++)peak=Math.max(peak,Byte.toUnsignedInt(strong[i]));
        t(peak>=92,"strong APT carrier reaches full scale: peak="+peak);
        var weak=Signal.sample("APT",7,-6,0,1_024_000,24,5).spectrum();
        int wmax=0;for(int i=0;i<weak.length;i++)wmax=Math.max(wmax,Byte.toUnsignedInt(weak[i]));
        t(wmax<70,"weak-link spectrum stays a calm floor: max="+wmax);
        int wsum=0;for(int i=0;i<weak.length;i++)wsum+=Byte.toUnsignedInt(weak[i]);
        t(wsum/64>=8&&wsum/64<=48,"weak-link floor in a sane band: mean="+(wsum/64));
        Geo.setOrigin(39.9042,116.4074);
        t(Math.abs(Geo.latOf(0)-Geo.ORIGIN_LAT)<1e-9,"world origin latitude");
        t(Math.abs(Geo.lonOf(0)-Geo.ORIGIN_LON)<1e-9,"world origin longitude");
        t(Geo.latOf(1000)<Geo.ORIGIN_LAT&&Math.abs(Geo.latOf(1000)-Geo.ORIGIN_LAT+1000.0/Geo.METRE_PER_DEG)<1e-9,"z=+1000 is 1 km south of origin");
        t(Geo.lonOf(1000)>Geo.ORIGIN_LON,"x=+1000 is east");
        t(Math.abs(Geo.zOf(Geo.latOf(-731))-(-731))<1e-6,"latitude round-trip");
        t(Math.abs(Geo.xOf(Geo.lonOf(420))-420)<1e-6,"longitude round-trip");
        var off=Geo.offset(Geo.ORIGIN_LAT,Geo.ORIGIN_LON,1000,0);t(Math.abs(off[0]-Geo.latOf(-1000))<1e-9,"1 km north is z=-1000");t(Math.abs(Geo.offset(Geo.ORIGIN_LAT,Geo.ORIGIN_LON,-1000,0)[0]-Geo.latOf(1000))<1e-9,"1 km south is z=+1000");
        t(Geo.bearing(40,116,41,116)<1e-6&&Math.abs(Geo.bearing(40,116,40,117)-90)<1,"great-circle bearing north/east");
        var obsA=Orbits.observerAt(new BlockPos(0,64,0));var obsB=Orbits.observerAt(new BlockPos(20_000,120,10_000));
        t(obsA.lat()!=obsB.lat()&&obsA.lon()!=obsB.lon()&&obsB.km()>.1,"per-device observers are independent");
        same(Orbits.CATALOG.size(),42);
        var ids=new java.util.HashSet<Integer>();boolean metaOk=true;
        for(var s0:Orbits.CATALOG){if(!ids.add(s0.id()))metaOk=false;if(s0.status()==null||s0.status().isEmpty()||s0.operator()==null||s0.operator().isEmpty()||s0.note()==null||s0.note().isEmpty())metaOk=false;}
        t(metaOk,"42-satellite catalog has unique NORAD ids and status/operator/note metadata");
        t(Orbits.sat(48808)!=null&&"Fengyun-4B".equals(Orbits.sat(48808).name()),"FY-4B uses corrected NORAD 48808");
        t(Orbits.sat(67246)!=null&&Orbits.sat(67756)!=null&&Orbits.sat(43491)!=null&&Orbits.sat(64723)!=null&&Orbits.sat(100530)!=null&&Orbits.sat(41105)!=null,"new FY-4C/FY-2H/Elektro-L 5/2/MTG entries present");
        t("VHF 137 MHz".equals(Orbits.band(Orbits.sat(25338)))&&"L 波段 1.7 GHz".equals(Orbits.band(Orbits.sat(60133)))&&"X 波段 7.8 GHz".equals(Orbits.band(Orbits.sat(59481))),"waveband labels");
        same(Orbits.sat(41836).polar(),"RHCP");same(Orbits.sat(60133).polar(),"LINEAR");same(Orbits.sat(40732).polar(),"LINEAR");
        same(Orbits.sat(43823).hz(),1_695_400_000L);same(Orbits.sat(43823).polar(),"RHCP");
        WxConfig.realisticSchedule=false;t(Orbits.transmitterOnAir(Orbits.sat(25338),1_700_000_000L),"off-air schedule disabled by default");
        var rows=new ArrayList<Map<String,Object>>();
        for(var sat:Orbits.CATALOG){
            var m=new LinkedHashMap<String,Object>();
            m.put("id",sat.id());m.put("name",sat.name());m.put("hz",sat.hz());m.put("mode",sat.mode());m.put("demo",sat.demo());m.put("geo",sat.geo());
            m.put("status",sat.status());m.put("operator",sat.operator());m.put("note",sat.note());m.put("band",Orbits.band(sat));
            m.put("width",sat.width());m.put("polar",sat.polar());m.put("threshold",sat.threshold());m.put("eirp",sat.eirp());
            m.put("look",new Orbits.Look(359.99,-89.99,35786.0,-123456.7,1767225600L));
            m.put("pass",(!sat.geo()&&!sat.demo())?new radio.orbit.Orbit.Pass(1767225600L,1767225900L,1767226200L,89.9):null);
            m.put("onAir",true);rows.add(m);
        }
        var catMap=new LinkedHashMap<String,Object>();catMap.put("utc",1767225600L);catMap.put("lat",23.1291);catMap.put("lon",113.2644);catMap.put("sample",false);catMap.put("online",true);catMap.put("source","CelesTrak weather 组，命中 42 颗");catMap.put("sats",rows);
        int catLen=Protocol.JSON.toJson(catMap).length();
        t(catLen<31000,"full 42-satellite catalog payload fits 32k state limit: chars="+catLen);
        byte[] sGa=new byte[Apt.VIDEO],sGb=new byte[Apt.VIDEO];for(int k=0;k<Apt.VIDEO;k++){sGa[k]=(byte)(k*255/(Apt.VIDEO-1));sGb[k]=(byte)(255-k*255/(Apt.VIDEO-1));}
        var base=Apt.modulate(Apt.line(sGa,sGb,"2","4",0),1,30,new SplittableRandom(11));float[] shifted=new float[base.length];
        for(int i=0;i<base.length;i++)shifted[(i+8)%base.length]=base[i];
        var sr=Apt.demodulateSearched(shifted,1);t(sr.line()!=null&&sr.shift()==8,"APT search recovers +8 sample offset at 3 samples/pixel, got "+sr.shift());
        byte[] va=new byte[Apt.VIDEO],vb=new byte[Apt.VIDEO],vm=new byte[Apt.VIDEO];Arrays.fill(va,(byte)80);Arrays.fill(vb,(byte)120);Arrays.fill(vm,(byte)4);
        var cleanLrpt=DigitalLink.lrptRow(va.clone(),vb.clone(),vm.clone(),22,4,99,Apt.VIDEO);
        var lostLrpt=DigitalLink.lrptRow(va.clone(),vb.clone(),vm.clone(),-10,4,99,Apt.VIDEO);
        t(cleanLrpt.rowLocked()&&cleanLrpt.uncorrectableUnits()==0,"LRPT clean lock at high margin");
        t(!lostLrpt.rowLocked(),"LRPT loses lock below Viterbi cliff");
        byte[] burstVa=va.clone(),burstVb=vb.clone(),burstVm=vm.clone();
        var burstLrpt=DigitalLink.lrptRow(burstVa,burstVb,burstVm,4.8,4,0,Apt.VIDEO);
        t(burstLrpt.uncorrectableUnits()>0&&burstLrpt.rowLocked()&&burstLrpt.constellation().length>0,"LRPT marginal burst produces real RS uncorrectable codeword without dropping whole row");
        var correctedLrpt=DigitalLink.lrptRow(va.clone(),vb.clone(),vm.clone(),4.8,4,12345,Apt.VIDEO);
        t(correctedLrpt.rowLocked()&&correctedLrpt.rsCorrected()>0,"LRPT marginal run reports real RS corrected symbol count");
        byte[] hVa=va.clone(),hVb=vb.clone(),hVm=vm.clone();
        var cleanHrit=DigitalLink.hritRow(hVa,hVb,hVm,20,5,7,Apt.VIDEO);t(cleanHrit.rowLocked()&&cleanHrit.uncorrectableUnits()==0,"HRIT clean segment pass");
        byte[] hLostVa=va.clone(),hLostVb=vb.clone(),hLostVm=vm.clone();
        var lostHrit=DigitalLink.hritRow(hLostVa,hLostVb,hLostVm,5.4,5,7,Apt.VIDEO);
        t(lostHrit.uncorrectableUnits()>0,"HRIT marginal link drops CCSDS segments");
        var ahrptClean=DigitalLink.ahrptRow(va.clone(),vb.clone(),vm.clone(),20,6,7,Apt.VIDEO);
        t(ahrptClean.rowLocked()&&ahrptClean.uncorrectableUnits()==0,"AHRPT QPSK CCSDS clean lock");
        var peer=new WxEntity.Ref(BlockPos.ZERO,0,UUID.randomUUID());
        t(Wiring.loss(new WxEntity.Link(peer,0,"coax_lowloss",10,0),1700)<Wiring.loss(new WxEntity.Link(peer,0,"coax",10,0),1700),"low-loss coax beats standard coax at L band");
        t(Reception.estimatedSwr(MODELS.get("dish_fixed"),1694_100_000L)>=1.0,"SWR estimate never below 1:1");
        t(Earth.ready(),"land mask loaded");
        t(Earth.land(39.9,116.4),"Beijing is on land");
        t(!Earth.land(-40,-140),"South Pacific is water");
        t(Earth.cloud(39.9,116.4,0)>=0&&Earth.cloud(39.9,116.4,0)<=1,"cloud in range");
        byte[] ga=new byte[Apt.VIDEO],gb=new byte[Apt.VIDEO];for(int k=0;k<Apt.VIDEO;k++){ga[k]=(byte)(k*255/(Apt.VIDEO-1));gb[k]=(byte)(255-k*255/(Apt.VIDEO-1));}
        var line=Apt.line(ga,gb,"2","4",0);
        var good=Apt.demodulate(Apt.modulate(line,1,34,new java.util.SplittableRandom(7)),1);
        t(good!=null,"sync locks at 34 dB");same(good.teleA().length,Apt.TELE);same(good.teleB().length,Apt.TELE);
        int worst=0;double sum=0;for(int k=0;k<Apt.VIDEO;k++){int e=Math.abs(Byte.toUnsignedInt(good.a()[k])-Byte.toUnsignedInt(ga[k]));worst=Math.max(worst,e);sum+=e;}
        t(sum/Apt.VIDEO<=4,"mean video error within 4 levels, got "+sum/Apt.VIDEO);
        t(worst<=40,"worst video error within 40 levels, got "+worst);
        t(Apt.demodulate(Apt.modulate(line,1,-20,new java.util.SplittableRandom(7)),1)==null,"no sync at -20 dB, line dropped");
        same(Apt.SYNC*2+Apt.SPACE*2+Apt.VIDEO*2+Apt.TELE*2,Apt.LINE);
        same(Signal.pixel(0,0,90,0,false),0);
        same(Signal.pixel(0,200,90,0,false),0xC8C8C8);
        int dropCol=Signal.pixel(0,120,120,0,true);
        t(((dropCol>>16)&255)<60,"dropped line renders as dark black bar, got "+Integer.toHexString(dropCol));
        var scan=new Images.Scan(BlockPos.ZERO,123);
        var img=scan.decode("fixture");same(img.missingRows(),img.height());same(img.missingPixels(),img.width()*img.height());
        int unImg=img.pixel(0,img.width()/2,5);t(((unImg>>16)&255)<50,"unrendered dropped row is dark, not magenta/purple");
        var output=new BufferedImage(img.width(),img.height(),BufferedImage.TYPE_INT_RGB);
        for(int y=0;y<img.height();y++)for(int x=0;x<img.width();x++)output.setRGB(x,y,0xff000000|img.pixel(0,x,y));
        var bytes=new ByteArrayOutputStream();t(ImageIO.write(output,"PNG",bytes),"PNG writer available");
        same(ImageIO.read(new ByteArrayInputStream(bytes.toByteArray())).getRGB(img.width()/2,5)&0xffffff,unImg);
    }
    static void aptFormat(){
        // Real NOAA APT framing: 39 sync + 47 space + 909 video + 45 telemetry per channel, twice = 2080 px.
        same(Apt.SYNC*2+Apt.SPACE*2+Apt.VIDEO*2+Apt.TELE*2,Apt.LINE);
        same(Apt.HALF*2,Apt.LINE);
        same(Apt.LINE*Apt.SPP,Apt.SAMPLES);
        same(Apt.RATE,12480);same(Apt.SPP,3);
        same(Apt.SYNC_A.length(),39);same(Apt.SYNC_B.length(),39);
        t(Apt.SYNC_A.startsWith("00001100")&&Apt.SYNC_B.startsWith("00001110"),"sync codes match NOAA APT A/B 39-bit patterns");
        // AVHRR telemetry: 16-entry tables per format, one level every 8 lines, 128-line cycle.
        same(Apt.telemetryLevel(false,"3b",0),27);same(Apt.telemetryLevel(false,"3b",8),60);
        same(Apt.telemetryLevel(false,"3b",127),95);same(Apt.telemetryLevel(false,"3b",128),27);
        same(Apt.telemetryLevel(true,"4",0),27);same(Apt.telemetryLevel(true,"4",127),126);
        same(Apt.telemetryLevel(false,"5",120),160);same(Apt.telemetryLevel(true,"3b",104),90);same(Apt.telemetryLevel(true,"1",104),0);
        t(Apt.infrared("3b")&&Apt.infrared("4")&&Apt.infrared("5")&&!Apt.infrared("1")&&!Apt.infrared("2"),"AVHRR 3b/4/5 are infrared formats, 1/2 visible");
        // Space polarity: IR default white, visible default black; first two rows of each 120-row cycle invert.
        same(Apt.spaceLevel("4",0),0);same(Apt.spaceLevel("4",2),255);same(Apt.spaceLevel("4",119),255);same(Apt.spaceLevel("4",120),0);
        same(Apt.spaceLevel("2",0),255);same(Apt.spaceLevel("2",2),0);same(Apt.spaceLevel("2",120),255);
        // rawRow layout matches the reference encoder pixel-for-pixel.
        byte[] va=new byte[Apt.VIDEO],vb=new byte[Apt.VIDEO];for(int k=0;k<Apt.VIDEO;k++){va[k]=(byte)(k%251);vb[k]=(byte)(250-k%251);}
        var ln=Apt.line(va,vb,"4","4",16);
        byte[] raw=Apt.rawRow(ln);
        same(raw.length,Apt.LINE);
        for(int k=0;k<Apt.SYNC;k++)same(Byte.toUnsignedInt(raw[k]),Apt.SYNC_A.charAt(k)=='1'?255:0);
        for(int k=0;k<Apt.SPACE;k++)same(Byte.toUnsignedInt(raw[Apt.SYNC+k]),ln.spaceA());
        for(int k=0;k<Apt.VIDEO;k++)same(Byte.toUnsignedInt(raw[Apt.SYNC+Apt.SPACE+k]),Byte.toUnsignedInt(va[k]));
        int teleA=Apt.SYNC+Apt.SPACE+Apt.VIDEO;
        for(int k=0;k<Apt.TELE;k++)same(Byte.toUnsignedInt(raw[teleA+k]),Apt.telemetryLevel(false,"4",16));
        for(int k=0;k<Apt.SYNC;k++)same(Byte.toUnsignedInt(raw[Apt.HALF+k]),Apt.SYNC_B.charAt(k)=='1'?255:0);
        int videoB=Apt.HALF+Apt.SYNC+Apt.SPACE;
        for(int k=0;k<Apt.VIDEO;k++)same(Byte.toUnsignedInt(raw[videoB+k]),Byte.toUnsignedInt(vb[k]));
        int teleB=Apt.HALF+Apt.SYNC+Apt.SPACE+Apt.VIDEO;
        for(int k=0;k<Apt.TELE;k++)same(Byte.toUnsignedInt(raw[teleB+k]),Apt.telemetryLevel(true,"4",16));
        // No infrared-damage fault mode: video and telemetry tables stay intact on both channels.
        same(Byte.toUnsignedInt(Apt.rawRow(Apt.line(va,vb,"4","4",0))[Apt.SYNC+Apt.SPACE+450]),Byte.toUnsignedInt(va[450]));
        // Full 12480 Hz / 2400 Hz modem round-trip recovers both video channels, telemetry arrays and space levels.
        var demo=Apt.line(va,vb,"2","4",16);
        var rx=Apt.demodulate(Apt.modulate(demo,1,34,new SplittableRandom(5)),1);
        t(rx!=null,"real 2080-pixel APT row demodulates at 34 dB");
        same(rx.teleA().length,Apt.TELE);same(rx.teleB().length,Apt.TELE);
        t(Math.abs(rx.spaceA()-Apt.spaceLevel("2",16))<=8&&Math.abs(rx.spaceB()-Apt.spaceLevel("4",16))<=8,"space segment levels recovered (dark visible / white IR)");
        double meanA=0,meanB=0;
        for(int k=0;k<Apt.VIDEO;k++){meanA+=Math.abs(Byte.toUnsignedInt(rx.a()[k])-Byte.toUnsignedInt(va[k]));meanB+=Math.abs(Byte.toUnsignedInt(rx.b()[k])-Byte.toUnsignedInt(vb[k]));}
        t(meanA/Apt.VIDEO<=4&&meanB/Apt.VIDEO<=4,"both video channels recovered within noise at 34 dB: "+meanA/Apt.VIDEO+"/"+meanB/Apt.VIDEO);
    }
    static void lrptLink(){
        // CCSDS TM randomizer known sequence (seed 0xFF).
        byte[] pn=new byte[8]; LrptLink.ccsdsRandomize(pn,0,8);
        byte[] expect={(byte)0xFF,0x48,0x0E,(byte)0xC0,(byte)0x9A,0x0D,0x70,(byte)0xBC};
        t(Arrays.equals(pn,expect),"CCSDS randomizer sequence FF 48 0E C0 9A 0D 70 BC");
        // RS(255,223): systematic encode + real correction up to 16 symbols, uncorrectable at 17.
        byte[] msg=new byte[223]; for(int i=0;i<223;i++)msg[i]=(byte)((i*37+11)&255);
        byte[] cw=new byte[255]; LrptLink.rsEncode(msg,0,cw,0);
        byte[] clean=cw.clone(); same(LrptLink.rsDecode(clean,0),0); t(Arrays.equals(clean,cw),"RS clean decode leaves codeword unchanged");
        for(int nerr:new int[]{1,8,16}){
            byte[] x=cw.clone(); var rnd=new SplittableRandom(nerr); var used=new java.util.HashSet<Integer>(); while(used.size()<nerr)used.add(rnd.nextInt(255));
            for(int p:used)x[p]^=(byte)(1+rnd.nextInt(255));
            same(LrptLink.rsDecode(x,0),nerr); t(Arrays.equals(x,cw),"RS corrects "+nerr+" symbol errors");
        }
        byte[] bad=cw.clone(); var rnd=new SplittableRandom(99); var used=new java.util.HashSet<Integer>(); while(used.size()<17)used.add(rnd.nextInt(255));
        for(int p:used)bad[p]^=(byte)(1+rnd.nextInt(255));
        same(LrptLink.rsDecode(bad,0),-1);
        // Real RRC/OQPSK/BPSK/QPSK waveform loopback + digital cliff.
        byte[] payload=new byte[892]; new SplittableRandom(3).nextBytes(payload);
        for(var mod:LrptLink.Mod.values()){
            var r=LrptLink.runFrame(payload,44,4,7L,mod);
            t(r.locked()&&r.payload()!=null&&Arrays.equals(r.payload(),payload),"real "+mod+" waveform CCSDS loopback payload identical");
            same(r.rsErrors().length,4); same(r.constellation().length,128);
            t(r.corrMetric()>63.5&&r.ber()<=0.0001,"high SNR "+mod+" correlator locked 64 and near-zero BER");
            var low=LrptLink.runFrame(payload,-10,4,7L,mod);
            t(!low.locked()&&low.payload()==null,"-10 dB margin "+mod+" fails ASM frame sync");
        }
        var marginal=LrptLink.runFrame(payload,4.8,4,12345L,LrptLink.Mod.BPSK);
        t(marginal.locked()&&marginal.payload()==null&&Arrays.stream(marginal.rsErrors()).anyMatch(e->e<0),"BPSK marginal 4.8 dB enters RS cliff (locked, uncorrectable codeword)");
        same(LrptLink.rowPayload(new byte[909],new byte[909],new byte[909],909).length,892);
        byte[] a=new byte[909],b=new byte[909],c=new byte[909]; Arrays.fill(a,(byte)60); Arrays.fill(b,(byte)120); Arrays.fill(c,(byte)4);
        var good=LrptLink.decodeRow(a,b,c,20,6,9,909,LrptLink.Mod.QPSK);
        t(good.locked()&&good.uncorrectable()==0&&good.unitsOk()==4,"AHRPT QPSK clean frame");
        var lost=LrptLink.decodeRow(a,b,c,-12,6,9,909,LrptLink.Mod.QPSK);
        t(!lost.locked()&&lost.unitsOk()==0,"AHRPT QPSK loses sync at low SNR");
        // Scan wiring: LRPT/HRIT rows populate real chain stats/constellation for the decoder panel.
        var lrptScan=new Images.Scan(BlockPos.ZERO,1_700_000_000L,"LRPT",0.5,false,null,4,23.1,113.3,10);
        var hritScan=new Images.Scan(BlockPos.ZERO,1_700_000_000L,"HRIT",0.5,false,null,5,23.1,113.3,10);
        for(int k=0;k<Apt.VIDEO;k++){
            lrptScan.a[0][k]=(byte)(k%200);lrptScan.b[0][k]=(byte)(255-k%200);lrptScan.m[0][k]=4;
            hritScan.a[0][k]=(byte)(k%200);hritScan.b[0][k]=(byte)(255-k%200);hritScan.m[0][k]=4;
        }
        lrptScan.row=0;lrptScan.decodeRow(20.0,1_700_000_000L);
        t(lrptScan.ok[0]&&lrptScan.lrptLock&&lrptScan.lrptConst.length==128&&lrptScan.lrptRs.length==4,"LRPT scan row populates real stats and constellation");
        t(lrptScan.lrptBer>=0&&lrptScan.lrptBer<1&&lrptScan.lrptCorr>60,"LRPT scan row BER/correlator recorded");
        hritScan.row=0;hritScan.decodeRow(22.0,1_700_000_000L);
        t(hritScan.ok[0]&&hritScan.segOk+hritScan.segLost==4&&hritScan.lrptConst.length==128&&hritScan.lrptCorr>60,"HRIT BPSK scan row populates segment stats and constellation");
    }
    static void georefProjection(){
        // Georef bilinear forward/inverse + dateline wrap.
        var g=new Georef(30,110,30,120,25,110,25,120);
        t(g.valid(),"georef valid");
        double[] c=g.latLon(0.5,0.5); t(Math.abs(c[0]-27.5)<1e-9&&Math.abs(c[1]-115)<1e-9,"georef bilinear center");
        double[] uv=g.uv(27.5,115); t(uv!=null&&Math.abs(uv[0]-0.5)<1e-6&&Math.abs(uv[1]-0.5)<1e-6,"georef inverse center");
        t(g.uv(40,115)==null&&g.uv(27.5,130)==null,"georef rejects points outside swath");
        var dl=new Georef(10,179,10,-179,8,179,8,-179);
        double[] mid=dl.latLon(0.5,0.5); t(Math.abs(Math.abs(mid[1])-180)<1e-6&&Math.abs(mid[0]-9)<1e-6,"georef handles dateline crossing");
        double[] uvd=dl.uv(9,180); t(uvd!=null&&Math.abs(uvd[0]-0.5)<1e-6&&Math.abs(uvd[1]-0.5)<1e-6,"georef inverse across dateline");
        t(!new Georef(0,0,0,0,0,0,0,0).valid(),"zero georef invalid");
        // Projection round-trips for all 4 kinds.
        double[] bounds={20,34,105,128};
        for(var kind:MapProjection.Kind.values()){
            var view=MapProjection.view(kind,bounds);
            for(double[] pt:new double[][]{{27,116},{22,108},{33,124}}){
                double[] uv2=view.project(pt[0],pt[1]); t(uv2!=null,"project "+kind+" not null");
                double[] back=view.unproject(uv2[0],uv2[1]);
                t(back!=null&&Math.abs(back[0]-pt[0])<1e-5&&Math.abs(Math.IEEEremainder(back[1]-pt[1],360))<1e-5,"projection roundtrip "+kind+" "+pt[0]+","+pt[1]);
            }
        }
        var south=MapProjection.view(MapProjection.Kind.STEREO,new double[]{-38,-20,110,135});
        double[] uvS=south.project(-30,122); double[] backS=south.unproject(uvS[0],uvS[1]);
        t(Math.abs(backS[0]+30)<1e-5&&Math.abs(backS[1]-122)<1e-5,"southern hemisphere polar stereographic roundtrip");
        // Skewed (rotated) polar swath georef: inverse solves bilinear system across the whole frame.
        var rot=new Georef(32,106,26,118,24,114,18,126);
        boolean skewOk=true;
        for(double u:new double[]{0,0.25,0.5,0.75,1})for(double v:new double[]{0,0.25,0.5,0.75,1}){
            double[] ll=rot.latLon(u,v); double[] uv2=rot.uv(ll[0],ll[1]);
            if(uv2==null||Math.abs(uv2[0]-u)>1e-4||Math.abs(uv2[1]-v)>1e-4)skewOk=false;
        }
        t(skewOk,"skewed swath georef forward/inverse roundtrip");
        // Legacy gallery JSON without georef still loads as a valid product with null georef.
        var legacy=Protocol.JSON.fromJson("{\"id\":\"01234567-89ab-cdef-0123-456789abcdef\",\"sat\":\"x\",\"utc\":0,\"missingRows\":0,\"missingPixels\":0,\"downlink\":\"APT\",\"fecInfo\":\"\",\"width\":2,\"height\":2,\"metresPerPixelX\":4000,\"metresPerPixelY\":4000,\"dropped\":\"00\",\"night\":\"00\"}",Images.Product.class);
        t(legacy!=null&&legacy.valid()&&legacy.georef()==null,"legacy product JSON without georef stays valid");
        // Decoded product carries georef; survives JSON roundtrip; live thumbnail works mid-scan.
        var scan=new Images.Scan(BlockPos.ZERO,1_700_000_000L,"APT",0.05,false,null,4,23.1,113.3,60);
        for(int r=0;r<60;r++){scan.ok[r]=true;scan.rowNight[r]=false;for(int col=0;col<Apt.VIDEO;col++){scan.a[r][col]=(byte)80;scan.b[r][col]=(byte)100;scan.cld[r][col]=0;scan.m[r][col]=4;}}
        var prod=scan.decode("fixture");
        t(prod.georef()!=null&&prod.georef().valid(),"decoded product carries valid four-corner georef");
        var json=Protocol.JSON.toJson(prod); var backProd=Protocol.JSON.fromJson(json,Images.Product.class);
        t(backProd.georef()!=null&&backProd.georef().valid()&&Math.abs(backProd.georef().nwLat()-prod.georef().nwLat())<1e-9,"product georef survives JSON roundtrip");
        var thumbScan=new Images.Scan(BlockPos.ZERO,1_700_000_000L,"APT",0.5,false,null,4,23.1,113.3,360);
        for(int r=0;r<30;r++){thumbScan.ok[r]=true;thumbScan.rowNight[r]=false;for(int col=0;col<Apt.VIDEO;col++){thumbScan.a[r][col]=(byte)(40+col/6);thumbScan.b[r][col]=(byte)90;thumbScan.cld[r][col]=0;thumbScan.m[r][col]=1;}}
        thumbScan.row=30;
        var th=Images.liveThumb(thumbScan,64,28);
        t(th!=null&&th.w()<=64&&th.h()<=28&&th.h()>=8&&th.rgb().length==th.w()*th.h()*3,"live thumb has bounded dims and RGB payload");
    }
    static void recordingRules(){
        same(RecordingRules.MIN_ROWS,4);
        t(!RecordingRules.canSave(0)&&!RecordingRules.canSave(3)&&RecordingRules.canSave(4)&&RecordingRules.canSave(120),"unified >=4 row save gate for all end paths");
        t(RecordingRules.hardAbortGraceMs()>=2000&&RecordingRules.hardAbortGraceMs()<=10_000,"hard failure observation grace bounded");
        // Propagation fades keep their real low SNR (drives per-row FEC/APT fade); hard failures map to dropped-row SNR.
        t(Math.abs(RecordingRules.rowSnr(false,true,2.3)-2.3)<1e-9,"signal fade passes real low SNR to row decoder");
        same(RecordingRules.rowSnr(false,false,28.0),RecordingRules.HARD_FAIL_ROW_SNR);
        t(RecordingRules.rowSnr(true,false,Double.NaN)==RecordingRules.HARD_FAIL_ROW_SNR,"non-finite SNR safely mapped to drop");
        same(Math.round(RecordingRules.rowSnr(false,false,Double.NEGATIVE_INFINITY)*100),Math.round(RecordingRules.HARD_FAIL_ROW_SNR*100));
        byte[] g=new byte[Apt.VIDEO],ib=new byte[Apt.VIDEO];for(int k=0;k<Apt.VIDEO;k++){g[k]=(byte)(k%200);ib[k]=(byte)(255-k%200);}
        var line=Apt.line(g,ib,"4","4",0);
        double hardSn=RecordingRules.rowSnr(false,false,30.0);
        t(Apt.demodulate(Apt.modulate(line,1,hardSn,new java.util.SplittableRandom(9)),1)==null,"rows sampled during hard link outage lose APT sync instead of rendering fake clean image");
        // Gallery page math.
        same(RecordingRules.pageCount(0,8),1);same(RecordingRules.pageCount(17,8),3);
        same(RecordingRules.clampPage(-5,17,8),0);same(RecordingRules.clampPage(99,17,8),2);same(RecordingRules.clampPage(1,17,8),1);
        // Stale background save completions never overwrite an active recording or newer save's status.
        t(!RecordingRules.mayUpdateStatus(true,true)&&!RecordingRules.mayUpdateStatus(false,false)&&RecordingRules.mayUpdateStatus(true,false),"status overwrite guard for concurrent saves and active recordings");
        t(!RecordingRules.advanceRowsDuringOutage(1000)&&RecordingRules.advanceRowsDuringOutage(-1),"hard outage pauses row advancement while healthy/fade advances");
        same(RecordingRules.outagePauseShiftMs(1000, 3500), 2500L);same(RecordingRules.outagePauseShiftMs(-1, 3500), 0L);same(RecordingRules.outagePauseShiftMs(5000, 3000), 0L);

        // Default observer is Guangzhou for wxsat only (independent from parent HMR observer); config overrides sync both Orbits & Geo.
        same(Geo.DEFAULT_LAT,23.1291);same(Geo.DEFAULT_LON,113.2644);
        double[] gzDefault=WxConfig.parseOrigin("","");
        t(Math.abs(gzDefault[0]-23.1291)<1e-9&&Math.abs(gzDefault[1]-113.2644)<1e-9,"empty origin_lat/origin_lon defaults to Guangzhou, not parent observer");
        double[] custom=WxConfig.parseOrigin(" 30.57 ","104.06");
        t(Math.abs(custom[0]-30.57)<1e-9&&Math.abs(custom[1]-104.06)<1e-9,"custom paired origin_lat/origin_lon respected");
        for(String[] bad:new String[][]{{"abc","104"},{"30",""},{"","104"},{null,"104"},{"89","104"},{"-90","10"},{"NaN","110"},{"Infinity","10"}}){
            double[] p=WxConfig.parseOrigin(bad[0],bad[1]);
            t(Math.abs(p[0]-23.1291)<1e-9&&Math.abs(p[1]-113.2644)<1e-9,"invalid/half-filled origin pair falls back to Guangzhou");
        }
        Orbits.setSite(gzDefault[0],gzDefault[1],Geo.DEFAULT_ALT_KM);
        t(Orbits.site().lat()==Geo.ORIGIN_LAT&&Math.abs(Orbits.site().lon()-Geo.ORIGIN_LON)<1e-9,"Orbits observer and Geo origin stay synchronized");
        t(Math.abs(Geo.latOf(0)-23.1291)<1e-9&&Math.abs(Geo.lonOf(0)-113.2644)<1e-9,"world origin (0,0) maps to Guangzhou");
        var obsGz=Orbits.observerAt(new BlockPos(0,110,0));
        t(Math.abs(obsGz.lat()-23.1291)<1e-6&&Math.abs(obsGz.lon()-113.2644)<1e-6,"observerAt origin block sits at Guangzhou with block altitude");
        Orbits.setSite(30.57,104.06,0.5);
        t(Math.abs(Orbits.site().lat()-30.57)<1e-9&&Math.abs(Geo.ORIGIN_LAT-30.57)<1e-9,"custom setSite updates both Orbits and Geo");
        Orbits.setSite(Geo.DEFAULT_LAT,Geo.DEFAULT_LON,Geo.DEFAULT_ALT_KM);
    }
    static int rp(int mode,int v,int ir,int mat,int cld,boolean night,boolean drop,int x,boolean frame){
        return Render.pixel(mode,v,ir,mat,cld,night,drop,x,50,200,100,frame,1_700_000_000L);
    }
    static void imaging(){
        // Hemisphere-opposite seasons at the exact same local solar time (UTC shifted by integer days).
        long dayBase=java.time.Instant.parse("2026-01-05T04:00:00Z").getEpochSecond();
        long jan=dayBase,jul=dayBase+181L*86_400L;
        double bjSummer=Earth.surfaceK(39.9,116.4,jul),bjWinter=Earth.surfaceK(39.9,116.4,jan);
        t(bjSummer>bjWinter+15,"NH land summer warmer than winter by >15 K at identical local time");
        double shSummer=Earth.surfaceK(-35.0,18.4,jan),shWinter=Earth.surfaceK(-35.0,18.4,jul);
        t(shSummer>shWinter,"SH seasonal cycle is opposite to NH at identical local time");
        // Diurnal cycle: 14:30 local warmer than 03:00 local at same date.
        long local1430=java.time.Instant.parse("2026-06-10T05:30:00Z").getEpochSecond();
        long local0300=java.time.Instant.parse("2026-06-10T18:00:00Z").getEpochSecond();
        t(Earth.surfaceK(39.9,116.4,local1430)>Earth.surfaceK(39.9,116.4,local0300)+9,"land diurnal cycle warmer at 14:30 than 03:00 local");
        // Ocean diurnal range much smaller than land diurnal range.
        double oceanRange=Math.abs(Earth.surfaceK(39.9,140.0,local1430)-Earth.surfaceK(39.9,140.0,local0300));
        t(oceanRange<4.5,"ocean diurnal temperature range is small (<4.5 K), got "+oceanRange);

        // Find a thin cirrus sample over ocean and a thick convective tower sample from the real model.
        long utcC=java.time.Instant.parse("2026-05-15T04:00:00Z").getEpochSecond();
        double cirLat=0,cirLon=0,towLat=0,towLon=0;Earth.CloudModel cir=null,tow=null;
        for(int lat=-64;lat<=64&&cir==null;lat+=2)for(int lon=-180;lon<180;lon+=2){
            if(Earth.land(lat,lon))continue;
            var cm=Earth.cloudModel(lat,lon,utcC);
            if(Geo.sunUp(lat,lon,utcC)>0.5&&cm.cirrusCover()>0.5&&cm.lowCover()<0.12&&cm.towerCover()<0.02&&cm.optical()<0.35&&cm.optical()>0.04){cir=cm;cirLat=lat;cirLon=lon;break;}
        }
        t(cir!=null,"model produces translucent cirrus veil patches without thick low cloud (daytime)");
        for(int lat=-55;lat<=65&&tow==null;lat+=2)for(int lon=-180;lon<180;lon+=2){
            if(Geo.sunUp(lat,lon,utcC)<=0.5)continue;
            var cm=Earth.cloudModel(lat,lon,utcC);
            if(cm.towerCover()>0.3&&cm.optical()>3.0){tow=cm;towLat=lat;towLon=lon;break;}
        }
        t(tow!=null,"model produces localized cumulonimbus towers");

        int seaLevel=64,mat=1;double lum=40;
        int cirPacked=Earth.sampleScene(cirLat,cirLon,seaLevel,seaLevel,mat,lum,0,0,utcC);
        int towPacked=Earth.sampleScene(towLat,towLon,seaLevel,seaLevel,mat,lum,0,0,utcC);
        int cirVis=cirPacked>>16,cirIr=(cirPacked>>8)&255,cirCld=cirPacked&255;
        int towVis=towPacked>>16,towIr=(towPacked>>8)&255;
        t(Math.exp(-cir.optical())>0.70,"thin cirrus transmits >70% visible light to ground (semi-transparent), optical="+cir.optical());
        int towCld=towPacked&255;
        t(cirCld>=0&&cirCld<=254&&cirCld<towCld,"thin cirrus opacity byte is below thick convective cloud opacity byte: cir="+cirCld+" tow="+towCld);
        t(towVis>cirVis+40,"thick convective clouds are much brighter than faint cirrus in visible: tow="+towVis+" cir="+cirVis);
        t(towIr>cirIr+35,"cumulonimbus tops are colder (brighter in IR) than cirrus veil: towIr="+towIr+" cirIr="+cirIr);

        // Thin cirrus over warm ground produces a clear IR cooling brightening vs clear sky baseline.
        double groundK=Earth.surfaceK(cirLat,cirLon,utcC);
        int clearIr=(int)Math.round(Math.clamp((305.0-groundK)/113.0*205.0+35.0,0,252));
        t(cirIr>clearIr+8,"thin cirrus is visibly cold/bright in IR despite faint visible signal: cirIr="+cirIr+" clearIr="+clearIr);

        // Game rain/thunder boosts convective towers in the regional model.
        double dryTowers=0,wetTowers=0;
        for(int lat=-20;lat<=20;lat+=4)for(int lon=-180;lon<180;lon+=4){
            dryTowers+=Earth.cloudModel(lat,lon,utcC,0,0).towerCover();
            wetTowers+=Earth.cloudModel(lat,lon,utcC,1.6,1.4).towerCover();
        }
        t(wetTowers>dryTowers*1.3+5,"game rain/thunder boost increases convective cloud cover: dry="+dryTowers+" wet="+wetTowers);

        // Lava heat anomaly maps to jet-black in cold=white IR polarity, and elevation lapse rate cools mountain pixels.
        int lavaPacked=Earth.sampleScene(20.0,-155.0,seaLevel,seaLevel,3,20,0,0,utcC);
        t(((lavaPacked>>8)&255)<15,"hot lava anomaly is dark hot-spot in IR, got "+((lavaPacked>>8)&255));
        double clearMountainLat=0,clearMountainLon=0;boolean foundClear=false;
        for(int lat=-70;lat<=70&&!foundClear;lat+=5)for(int lon=-180;lon<180;lon+=5){
            if(Earth.cloudModel(lat,lon,utcC).optical()<0.005){clearMountainLat=lat;clearMountainLon=lon;foundClear=true;break;}
        }
        int lowIr=(Earth.sampleScene(clearMountainLat,clearMountainLon,64,64,0,60,0,0,utcC)>>8)&255;
        int highIr=(Earth.sampleScene(clearMountainLat,clearMountainLon,1064,64,0,60,0,0,utcC)>>8)&255;
        t(highIr>lowIr+8,"6.5 K/km environmental lapse rate cools 1 km higher ground (brighter in IR): low="+lowIr+" high="+highIr);
        t(Earth.cloudModel(Double.NaN,10,utcC).cover()==0,"NaN latitude safely returns clear cloud model");

        // Spatial smoothness regression (prevents epoch-times-latitude shear tearing and sub-pixel aliasing):
        // across the wind-reversal transition latitudes (10..35 deg) adjacent 4 km pixels must vary smoothly.
        double sumCoverDelta=0,sumOptDelta=0;int samples=0;
        var deltas=new ArrayList<Double>();
        long[] times={utcC,utcC+86_400L*90,utcC-86_400L*120};
        for(long tm:times)for(int lat10=100;lat10<=350;lat10+=3)for(int lon10=-1800;lon10<1800;lon10+=137){
            double la=lat10/10.0,lo=lon10/10.0;
            var cm1=Earth.cloudModel(la,lo,tm);
            var cm2=Earth.cloudModel(la+0.036,lo+0.036,tm);
            double dc=Math.abs(cm1.cover()-cm2.cover()),dopt=Math.abs(cm1.optical()-cm2.optical());
            sumCoverDelta+=dc;sumOptDelta+=dopt;deltas.add(dc);samples++;
        }
        Collections.sort(deltas);
        double p995=deltas.get((int)(deltas.size()*0.995));
        t(sumCoverDelta/samples<0.05,"mean adjacent-pixel cloud cover delta is smooth (<0.05): "+sumCoverDelta/samples);
        t(p995<0.35,"99.5% of adjacent-pixel cover deltas <0.35 (no comb tearing, smooth slopes allowed): p99.5="+p995);
        t(sumOptDelta/samples<0.35,"mean adjacent-pixel optical depth delta stays bounded (<0.35): "+sumOptDelta/samples);

        // APT sync tracking stability regression: sharp coastline-like edge must stay aligned line-to-line without 0/1 shift toggling.
        var trackScan=new Images.Scan(BlockPos.ZERO,utcC,"APT",0.5,false,null,4,30.0,110.0,80);
        trackScan.rowNight[0]=false;
        for(int r=0;r<80;r++){
            trackScan.rowNight[r]=false;
            for(int c=0;c<Apt.VIDEO;c++)trackScan.a[r][c]=(byte)(c<450?30:230);
            trackScan.row=r;
            trackScan.decodeRow(20.0,utcC+r);
        }
        int minEdge=Integer.MAX_VALUE,maxEdge=Integer.MIN_VALUE;int locked=0;
        for(int r=0;r<80;r++){
            if(!trackScan.ok[r])continue;
            locked++;
            for(int c=1;c<Apt.VIDEO-1;c++){
                if(Byte.toUnsignedInt(trackScan.a[r][c-1])<130&&Byte.toUnsignedInt(trackScan.a[r][c])>=130){minEdge=Math.min(minEdge,c);maxEdge=Math.max(maxEdge,c);break;}
            }
        }
        t(locked>=75,"APT tracking keeps lock at moderate SNR 20 dB: locked="+locked);
        t(maxEdge-minEdge<=2,"tracked sync shift does not toggle pixel alignment between rows: edge range="+(maxEdge-minEdge)+" cols");
    }
    static void rendering(){
        // Clouds in false colour turn white, never bright blue or green.
        int thick=rp(1,235,225,1,254,false,false,50,false);
        t(((thick>>16)&255)>242&&((thick>>8)&255)>242&&(thick&255)>242,"thick cloud over ocean renders pure white, got "+Integer.toHexString(thick));
        int waterClear=rp(1,20,60,1,0,false,false,50,false);
        int waterVeil=rp(1,40,70,1,90,false,false,50,false);
        t((waterClear&255)>((waterClear>>16)&255)+60,"clear ocean false colour is deep blue");
        t(((waterVeil>>16)&255)>((waterClear>>16)&255)+35,"thin cloud veil blends white over blue water instead of saturated blue");
        // Nighttime false colour is IR temperature enhancement (cold tops white, warm ground dark).
        int nightCold=rp(1,40,232,4,200,true,false,50,false),nightWarm=rp(1,40,48,1,0,true,false,50,false);
        t(((nightCold>>16)&255)>215,"night cold cloud top renders bright white");
        t(((nightWarm>>16)&255)<90&&((nightWarm>>8)&255)<100,"night warm surface renders dark slate, not material green/blue");
        // Thermal palette: warmer than 0x792248 and 0x602B82; none of the legacy purple/magenta hint colours appear anywhere.
        for(int mode=0;mode<5;mode++)for(int v:new int[]{0,50,120,250,255})for(int ir:new int[]{40,150,240,255})for(int m:new int[]{0,1,4,7})for(int c:new int[]{0,120,254,255}){
            for(boolean drop:new boolean[]{false,true}){
                int p=rp(mode,v,ir,m,c,false,drop,50,true);
                t(p!=0x792248&&p!=0x602B82,"legacy purple/magenta colours removed");
            }
        }
        int unloaded=rp(1,255,255,0,255,false,false,50,false);
        t(((unloaded>>16)&255)>=18&&((unloaded>>16)&255)<45,"unloaded chunk renders subtle dark slate");
        int digLoss=rp(1,255,255,Render.DIGITAL_LOSS_MAT,255,false,false,50,false);
        t(((digLoss>>16)&255)<60,"digital segment loss renders dark noisy flecks");

        // APT frame bars: real 39-bit Sync A/B patterns in the side strips, AVHRR telemetry wedge, dropped line black across bars.
        int syncW=Math.max(2,(int)Math.round(200*0.028)),teleW=Math.max(3,(int)Math.round(200*0.024));
        int brightA=-1,darkA=-1,brightB=-1,darkB=-1;
        for(int x=0;x<syncW;x++){
            int bit=(int)Math.min(Apt.SYNC-1,(long)x*Apt.SYNC/syncW);
            int gA=(rp(0,120,120,0,0,false,false,x,true)>>16)&255;
            if(Apt.syncBit(false,bit)&&gA>200)brightA=x;
            if(!Apt.syncBit(false,bit)&&gA<50)darkA=x;
            int gB=(rp(0,120,120,0,0,false,false,200-syncW-teleW+x,true)>>16)&255;
            if(Apt.syncBit(true,bit)&&gB>200)brightB=x;
            if(!Apt.syncBit(true,bit)&&gB<50)darkB=x;
        }
        t(brightA>=0&&darkA>=0&&brightB>=0&&darkB>=0,"Sync A/B strips follow real 39-bit 1040/832 Hz patterns");
        var wedges=new java.util.HashSet<Integer>();
        boolean wedgeMatches=true;
        for(int y=0;y<100;y++){
            int expect=Apt.telemetryLevel(true,"4",y);
            int got=Render.pixel(0,0,0,0,0,false,false,197,y,200,100,true,1_700_000_000L);
            int g=(got>>16)&255;wedges.add(g);
            if(g!=expect)wedgeMatches=false;
        }
        t(wedges.size()>=6,"telemetry calibration wedge strip has >=6 distinct grey levels, got "+wedges.size());
        t(wedgeMatches,"telemetry wedge follows AVHRR format-4 16-level table (8 rows per step)");
        int dropOnSync=rp(0,200,200,0,0,false,true,brightA>=0?brightA:0,true);
        t(((dropOnSync>>16)&255)<50,"APT dropped line blacks out sync strip too (classic black dropout streak)");
        int irGray=Render.pixel(3,20,180,1,0,false,false,50,50,200,100,false,0);
        t(irGray==((180<<16)|(180<<8)|180),"mode 3 renders infrared grayscale B channel");
        int comp=Render.pixel(4,60,150,4,0,false,false,50,50,200,100,false,0);
        t(comp==((60<<16)|(((60+150)/2)<<8)|150),"mode 4 renders RGB composite R=vis G=(vis+ir)/2 B=ir");
    }
    static void scanAndTransfer() throws Exception {
        // Preview dimension aspect preservation and bounds.
        int[] pd=Images.previewDims(3_636_000,1_332_000);
        t(pd[0]>=32&&pd[0]<=320&&pd[1]>=24&&pd[1]<=180,"preview dims inside limits");
        t(Math.abs((double)pd[0]/pd[1] - 3_636_000.0/1_332_000.0)<0.05,"preview preserves ground swath aspect ratio: "+pd[0]+"x"+pd[1]);
        int[] tall=Images.previewDims(1_000_000,100_000_000);
        t(tall[1]==180&&tall[0]>=32,"extreme tall strip clamps height without collapsing width");

        // GEO sector north-up orientation and west-left/east-right ordering.
        var geoScan=new Images.Scan(BlockPos.ZERO,1_700_000_000L,"HRIT",0.5,true,null,5,0,0,360);
        t(geoScan.rows()==360,"custom passLines respected in Scan");
        t(geoScan.groundLatLon(0,450)[0]>geoScan.groundLatLon(359,450)[0]+5,"HRIT row 0 is north of last row (north-up, not inverted)");
        t(geoScan.groundLatLon(180,0)[1]<geoScan.groundLatLon(180,908)[1],"HRIT left column west of right column");
        t(Images.pixelMetres("HRIT")==3000.0,"HRIT sector pixel spacing 3 km");

        // Mid-row column resumption: pre-existing tail bytes beyond col=300 must be overwritten.
        var resumeScan=new Images.Scan(BlockPos.ZERO,1_700_000_000L,"APT",0.05,false,null,4,39.9,116.4,60);
        resumeScan.startMillis=System.currentTimeMillis()-3_600_000L;
        resumeScan.col=300;
        resumeScan.a[0][908]=0;resumeScan.a[0][450]=0;
        resumeScan.advance(null,t->30.0,5_000_000_000L);
        t(resumeScan.full()&&resumeScan.col==0,"scan resumed from mid-row completes all rows and resets column cursor");
        t(resumeScan.a[0][908]==Signal.MISSING&&resumeScan.a[0][450]==Signal.MISSING,"columns 300..908 of partially scanned row were sampled, not skipped");
        var budgetScan=new Images.Scan(BlockPos.ZERO,1_700_000_000L,"APT",0.05,false,null,4,39.9,116.4,60);
        budgetScan.startMillis=System.currentTimeMillis()-3_600_000L;
        budgetScan.advance(null,t->30.0,200_000L);
        t(budgetScan.row<budgetScan.totalRows&&budgetScan.col%32==0&&budgetScan.col<=Apt.VIDEO,"small budget slices rows by 32 columns and stops before completing all rows: row="+budgetScan.row+" col="+budgetScan.col);

        // Box-filter downsample averages source blocks (LRPT has no APT side bars so pure pixel values checked).
        var ds=new Images.Scan(BlockPos.ZERO,1_700_000_000L,"LRPT",0.5,false,null,4,0,0,120);
        for(int r=0;r<120;r++){ds.ok[r]=true;ds.rowNight[r]=false;for(int c=0;c<Apt.VIDEO;c++){ds.a[r][c]=(byte)(c<Apt.VIDEO/2?40:200);ds.b[r][c]=(byte)90;ds.cld[r][c]=0;ds.m[r][c]=4;}}
        var prod=ds.decode("fixture");
        t(prod.valid(),"decoded preview Product is valid");
        int leftG=Byte.toUnsignedInt(prod.visible()[prod.width()/4]),rightG=Byte.toUnsignedInt(prod.visible()[prod.width()*3/4]);
        t(Math.abs(leftG-40)<=2&&Math.abs(rightG-200)<=2,"box-average preserves smooth block levels: left="+leftG+" right="+rightG);
        // Dropped source rows majority -> preview row dropped flag and black-bar pixel.
        for(int r=0;r<10;r++)ds.ok[r]=false;
        var prodDrop=ds.decode("fixture");
        t(prodDrop.dropped().charAt(0)=='1'&&prodDrop.missingRows()>=1,"dropped source rows mark preview dropped flag");
        int dp=prodDrop.pixel(0,prodDrop.width()/2,0);
        t(((dp>>16)&255)<50,"dropped preview row renders dark streak");

        // Legacy 80x80 JSON without cloud/night/width/height deserializes cleanly and stays usable.
        StringBuilder vj=new StringBuilder("[");
        for(int i=0;i<6400;i++){if(i>0)vj.append(',');vj.append(i%250);}
        vj.append(']');
        String legacyJson="{\"id\":\""+UUID.randomUUID()+"\",\"sat\":\"NOAA-19\",\"utc\":1700000000,\"missingRows\":0,\"missingPixels\":0,\"visible\":"+vj+",\"infrared\":"+vj+",\"land\":"+vj+",\"dropped\":\""+"0".repeat(80)+"\",\"downlink\":\"APT\",\"fecInfo\":\"legacy\"}";
        var legacyP=Protocol.JSON.fromJson(legacyJson,Images.Product.class);
        t(legacyP!=null&&legacyP.valid()&&legacyP.width()==80&&legacyP.height()==80,"legacy gallery JSON normalizes via compact constructor");
        t(legacyP.pixel(1,40,40)!=0,"legacy product renders non-zero pixel");

        // Round-trip new Product JSON through Gson.
        var roundP=Protocol.JSON.fromJson(Protocol.JSON.toJson(prod),Images.Product.class);
        t(roundP.valid()&&roundP.width()==prod.width()&&roundP.height()==prod.height(),"new Product JSON round-trip preserves dimensions");
        t(roundP.pixel(1,prod.width()/3,prod.height()/3)==prod.pixel(1,prod.width()/3,prod.height()/3),"round-trip pixel rendering identical");

        // Binary pack -> split -> shuffled/duplicated chunks -> assemble -> unpack -> fromParts.
        byte[] c0=new byte[prod.width()*prod.height()],c1=c0.clone(),c2=c0.clone(),c3=c0.clone();
        System.arraycopy(prod.visible(),0,c0,0,c0.length);System.arraycopy(prod.infrared(),0,c1,0,c1.length);
        System.arraycopy(prod.land(),0,c2,0,c2.length);System.arraycopy(prod.cloud(),0,c3,0,c3.length);
        byte[] packed=ImageTransfer.pack(c0,c1,c2,c3);
        var parts=ImageTransfer.split(packed);
        t(parts.size()<=ImageTransfer.MAX_PARTS&&packed.length<ImageTransfer.CHUNK_BYTES*ImageTransfer.MAX_PARTS,"packed image splits into bounded part count: "+parts.size());
        String metaJson=Protocol.JSON.toJson(prod.meta());
        t(metaJson.length()<ImageTransfer.MAX_META_CHARS,"image meta JSON fits 4096-char field: "+metaJson.length());
        var assembler=new ImageTransfer.Assembler();
        String tx="test-transfer-1";
        // Deliver in reverse order (non-final parts all full CHUNK_BYTES so order-independent works).
        ImageTransfer.Assembly lastAsm=ImageTransfer.Assembly.WAITING;
        for(int i=parts.size()-1;i>=0;i--){
            lastAsm=assembler.accept(tx,metaJson,i,parts.size(),parts.get(i),1_000L);
            // Duplicate delivery of an already-seen part must not corrupt assembly.
            var dup=assembler.accept(tx,metaJson,i,parts.size(),parts.get(i),1_001L);
            t(i>0?!lastAsm.complete()&&!dup.complete():true,"incomplete assembly waits for all parts (or completes only on final missing part)");
        }
        // The loop above completed at some iteration; run a clean sequential assembler to capture the completed Assembly object deterministically.
        var asm2=new ImageTransfer.Assembler();
        ImageTransfer.Assembly done=ImageTransfer.Assembly.WAITING;
        for(int i=0;i<parts.size();i++)done=asm2.accept(tx,metaJson,i,parts.size(),parts.get(i),2_000L);
        t(done.complete()&&asm2.pendingCount()==0,"complete assembly returns packed bytes and clears slot");
        var unpacked=ImageTransfer.unpack(done.packed(),4*c0.length);
        var rebuilt=Images.fromParts(Protocol.JSON.fromJson(metaJson,Images.ImageMeta.class),unpacked);
        t(rebuilt!=null&&rebuilt.valid(),"fromParts rebuilds valid Product from meta+planes");
        t(Arrays.equals(rebuilt.visible(),c0)&&Arrays.equals(rebuilt.infrared(),c1)&&Arrays.equals(rebuilt.land(),c2)&&Arrays.equals(rebuilt.cloud(),c3),"all 4 channels byte-identical after zlib pack/unpack");

        // Negative/boundary checks for assembler and decompressor.
        t(rejectAssembler(a->a.accept("tx2",metaJson,0,2,new byte[100],0)),"non-final short chunk rejected");
        t(rejectAssembler(a->a.accept("tx2",metaJson,2,2,new byte[ImageTransfer.CHUNK_BYTES],0)),"part index >= total rejected");
        t(rejectAssembler(a->{a.accept("tx3",metaJson,0,2,new byte[ImageTransfer.CHUNK_BYTES],0);a.accept("tx3","{\"different\":1}",1,2,new byte[10],1);}),"mismatched meta for same transfer id rejected");
        var asmT=new ImageTransfer.Assembler();
        asmT.accept("tx4",metaJson,0,3,new byte[ImageTransfer.CHUNK_BYTES],0);
        asmT.accept("tx4","{\"fresh\":1}",1,2,new byte[ImageTransfer.CHUNK_BYTES],ImageTransfer.TIMEOUT_MS+50);
        t(asmT.pendingCount()==1,"timed-out stale parts evicted so same transfer id can start fresh without header conflict");
        t(rejectIO(()->ImageTransfer.unpack(new byte[]{1,2,3,4},400)),"garbage deflate bytes rejected with IOException");
        byte[] bomb=ImageTransfer.pack(new byte[20_000],new byte[20_000],new byte[20_000],new byte[20_000]);
        t(rejectIO(()->ImageTransfer.unpack(bomb,40_000)),"oversized decompression output rejected instead of OOM/overflow");

        // Real Minecraft RegistryFriendlyByteBuf wire codec round-trip and readByteArray cap enforcement.
        var regAccess=(net.minecraft.core.RegistryAccess)java.lang.reflect.Proxy.newProxyInstance(OfflineChecks.class.getClassLoader(),new Class<?>[]{net.minecraft.core.RegistryAccess.class},(p,m,args)->Optional.empty());
        var buf=new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(),regAccess);
        try{
            byte[] wireData=new byte[ImageTransfer.CHUNK_BYTES];new SplittableRandom(5).nextBytes(wireData);
            var pkt=new Protocol.ImageChunk("wire-transfer-1",metaJson,0,2,wireData);
            Protocol.ImageChunk.CODEC.encode(buf,pkt);
            var dec=Protocol.ImageChunk.CODEC.decode(buf);
            t(dec.transfer().equals(pkt.transfer())&&dec.part()==0&&dec.total()==2&&Arrays.equals(dec.data(),wireData),"Protocol.ImageChunk wire codec round-trip byte-identical");
            t(buf.readableBytes()==0,"wire codec consumed exact byte count");

            byte[] oversize=new byte[ImageTransfer.CHUNK_BYTES+1];
            var badPkt=new Protocol.ImageChunk("wire-oversize",metaJson,1,2,oversize);
            Protocol.ImageChunk.CODEC.encode(buf,badPkt);
            boolean threw=false;
            try{Protocol.ImageChunk.CODEC.decode(buf);}catch(RuntimeException ex){threw=true;}
            t(threw,"readByteArray cap rejects oversized wire payload > CHUNK_BYTES");
        }finally{buf.release();}
        diskGalleryChecks();
    }

    static void diskGalleryChecks() throws Exception {
        Path tmp=Files.createTempDirectory("wxsat-gallery-test");
        try{
            var scan=new Images.Scan(BlockPos.ZERO,1_700_000_000L,"APT",0.05,false,null,4,39.9,116.4,60);
            for(int r=0;r<60;r++){scan.ok[r]=true;scan.rowNight[r]=false;for(int c=0;c<Apt.VIDEO;c++){scan.a[r][c]=(byte)(30+c*200/Apt.VIDEO);scan.b[r][c]=(byte)(60+c*170/Apt.VIDEO);scan.cld[r][c]=(byte)(c%3==0?200:0);scan.m[r][c]=(byte)(c<Apt.VIDEO/3?1:4);}}
            var prod=scan.decode("NOAA-19");
            t(scan.writeAllPngs(tmp,prod.id()),"writeAllPngs succeeded");
            for(String suffix:new String[]{".png","_gray.png","_ir.png"}){
                Path p=tmp.resolve(prod.id()+suffix);
                t(Files.isRegularFile(p),"full-res PNG exists: "+suffix);
                BufferedImage bi=ImageIO.read(p.toFile());
                t(bi!=null&&bi.getWidth()==Apt.VIDEO&&bi.getHeight()==60,"full-res PNG dimensions 909x60 for "+suffix);
            }
            BufferedImage mainImg=ImageIO.read(tmp.resolve(prod.id()+".png").toFile());
            int sw=Math.max(2,(int)Math.round(Apt.VIDEO*0.028));
            boolean syncBright=false,syncDark=false;
            for(int x=0;x<sw;x++){
                int bit=(int)Math.min(Apt.SYNC-1,(long)x*Apt.SYNC/sw);
                int g=(mainImg.getRGB(x,0)>>16)&255;
                if(Apt.syncBit(false,bit)&&g>200)syncBright=true;
                if(!Apt.syncBit(false,bit)&&g<50)syncDark=true;
            }
            t(syncBright&&syncDark,"full-res PNG includes real APT Sync A bars in the left strip");
            t(!Files.exists(tmp.resolve(prod.id()+".json")),"saveToDir not called yet, no JSON committed");
            t(Images.saveToDir(tmp,prod,0),"saveToDir keep=0 succeeds for first product");

            // Save 20 distinct products with keep=0: nothing auto-deleted.
            UUID ownerId=UUID.randomUUID();
            List<UUID> ids=new ArrayList<>();ids.add(UUID.fromString(prod.id()));
            for(int i=1;i<20;i++){
                UUID pid=UUID.randomUUID();ids.add(pid);
                var p2=new Images.Product(pid.toString(),"NOAA-19",1_700_000_000L+i,prod.missingRows(),prod.missingPixels(),prod.visible(),prod.infrared(),prod.land(),prod.cloud(),prod.dropped(),prod.night(),prod.width(),prod.height(),prod.metresPerPixelX(),prod.metresPerPixelY(),prod.downlink(),prod.fecInfo());
                t(scan.writeAllPngs(tmp,pid.toString()),"PNGs written for product "+i);
                t(Images.saveToDir(tmp,p2,0),"saveToDir keep=0 succeeds for "+i);
            }
            Files.writeString(tmp.resolve("notes.json"),"player note, not a scan");
            Files.writeString(tmp.resolve("user-data.png"),"not ours");
            try(var ls=Files.list(tmp)){
                long jsonCount=ls.filter(q->q.getFileName().toString().endsWith(".json")&&!q.getFileName().toString().equals("notes.json")).count();
                t(jsonCount==20,"keep=0 retains all 20 gallery JSONs (pagination has real history), got "+jsonCount);
            }
            // Explicit positive cap prunes only verified UUID-named files and never leaves orphan PNGs or deletes foreign files.
            t(Images.saveToDir(tmp,prod,3),"keep=3 save succeeds");
            try(var ls=Files.list(tmp)){
                var all=ls.toList();
                long uuidJsons=all.stream().filter(q->q.getFileName().toString().endsWith(".json")&&!q.getFileName().toString().equals("notes.json")).count();
                t(uuidJsons==3,"keep=3 caps UUID gallery JSONs to 3, got "+uuidJsons);
                for(Path q:all){
                    String name=q.getFileName().toString();
                    if(name.endsWith(".png")&&!name.equals("user-data.png")){
                        String base=name.substring(0,name.lastIndexOf(".png"));
                        if(base.endsWith("_gray"))base=base.substring(0,base.length()-5);
                        if(base.endsWith("_ir"))base=base.substring(0,base.length()-3);
                        t(Files.exists(tmp.resolve(base+".json")),"no orphan PNG left behind: "+name);
                    }
                }
            }
            t(Files.exists(tmp.resolve("notes.json"))&&Files.exists(tmp.resolve("user-data.png")),"foreign non-UUID files never deleted by gallery retention");

            // Path traversal or non-UUID product id rejected before touching disk.
            var evil=new Images.Product("../escape-outside", "x", 1L, 0,0,prod.visible(),prod.infrared(),prod.land(),prod.cloud(),prod.dropped(),prod.night(),prod.width(),prod.height(),4000,4000,"APT","");
            t(!Images.saveToDir(tmp,evil,0),"non-UUID/path-traversal product id rejected");
            t(!Files.exists(tmp.getParent().resolve("escape-outside.json")),"no file written outside gallery directory");
        }finally{
            try(var walk=Files.walk(tmp)){for(Path p:walk.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}
        }
    }
    @FunctionalInterface interface AsmAction{void run(ImageTransfer.Assembler a)throws Exception;}
    static boolean rejectAssembler(AsmAction act){
        try{act.run(new ImageTransfer.Assembler());return false;}catch(IllegalArgumentException ex){return true;}catch(Exception ex){return false;}
    }
    @FunctionalInterface interface IoAction{void run()throws Exception;}
    static boolean rejectIO(IoAction act){
        try{act.run();return false;}catch(java.io.IOException|IllegalArgumentException ex){return true;}catch(Exception ex){return false;}
    }
    public static void main(String[] args) throws Exception{orbit();
        cycloneAndProducts();circuits();signal();aptFormat();lrptLink();georefProjection();recordingRules();imaging();rendering();scanAndTransfer();System.out.println("HamRadio-wxsat: "+checks+" offline assertions passed (no game process)");}
}

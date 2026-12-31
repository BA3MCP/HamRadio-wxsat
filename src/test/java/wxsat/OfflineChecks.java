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
        same(Orbits.CATALOG.size(),36);
        same(Orbits.sat(41836).polar(),"RHCP");same(Orbits.sat(60133).polar(),"LINEAR");same(Orbits.sat(40732).polar(),"LINEAR");
        same(Orbits.sat(43823).hz(),1_695_400_000L);same(Orbits.sat(43823).polar(),"RHCP");
        WxConfig.realisticSchedule=false;t(Orbits.transmitterOnAir(Orbits.sat(25338),1_700_000_000L),"off-air schedule disabled by default");
        byte[] sGa=new byte[Apt.VIDEO],sGb=new byte[Apt.VIDEO],sTele=new byte[Apt.TELE];for(int k=0;k<Apt.VIDEO;k++){sGa[k]=(byte)(k*255/(Apt.VIDEO-1));sGb[k]=(byte)(255-k*255/(Apt.VIDEO-1));}
        var base=Apt.modulate(new Apt.Line(sGa,sGb,sTele),1,30,new SplittableRandom(11));float[] shifted=new float[base.length];
        for(int i=0;i<base.length;i++)shifted[(i+8)%base.length]=base[i];
        var sr=Apt.demodulateSearched(shifted,1);t(sr.line()!=null&&sr.shift()==8,"APT search recovers +8 sample offset, got "+sr.shift());
        byte[] va=new byte[Apt.VIDEO],vb=new byte[Apt.VIDEO],vm=new byte[Apt.VIDEO];Arrays.fill(va,(byte)80);Arrays.fill(vb,(byte)120);Arrays.fill(vm,(byte)4);
        var cleanLrpt=DigitalLink.lrptRow(va.clone(),vb.clone(),vm.clone(),22,4,99,Apt.VIDEO);
        var lostLrpt=DigitalLink.lrptRow(va.clone(),vb.clone(),vm.clone(),-10,4,99,Apt.VIDEO);
        t(cleanLrpt.rowLocked()&&cleanLrpt.uncorrectableUnits()==0,"LRPT clean lock at high margin");
        t(!lostLrpt.rowLocked(),"LRPT loses lock below Viterbi cliff");
        byte[] burstVa=va.clone(),burstVb=vb.clone(),burstVm=vm.clone();
        var burstLrpt=DigitalLink.lrptRow(burstVa,burstVb,burstVm,4.8,4,12345,Apt.VIDEO);
        t(burstLrpt.uncorrectableUnits()>0&&burstLrpt.rowLocked(),"LRPT marginal burst produces RS uncorrectable blocks without dropping whole row");
        byte[] hVa=va.clone(),hVb=vb.clone(),hVm=vm.clone();
        var cleanHrit=DigitalLink.hritRow(hVa,hVb,hVm,20,5,7,Apt.VIDEO);t(cleanHrit.rowLocked()&&cleanHrit.uncorrectableUnits()==0,"HRIT clean segment pass");
        byte[] hLostVa=va.clone(),hLostVb=vb.clone(),hLostVm=vm.clone();
        var lostHrit=DigitalLink.hritRow(hLostVa,hLostVb,hLostVm,5.4,5,3,Apt.VIDEO);
        t(lostHrit.uncorrectableUnits()>0,"HRIT marginal link drops CCSDS segments");
        var peer=new WxEntity.Ref(BlockPos.ZERO,0,UUID.randomUUID());
        t(Wiring.loss(new WxEntity.Link(peer,0,"coax_lowloss",10,0),1700)<Wiring.loss(new WxEntity.Link(peer,0,"coax",10,0),1700),"low-loss coax beats standard coax at L band");
        t(Reception.estimatedSwr(MODELS.get("dish_fixed"),1694_100_000L)>=1.0,"SWR estimate never below 1:1");
        t(Earth.ready(),"land mask loaded");
        t(Earth.land(39.9,116.4),"Beijing is on land");
        t(!Earth.land(-40,-140),"South Pacific is water");
        t(Earth.cloud(39.9,116.4,0)>=0&&Earth.cloud(39.9,116.4,0)<=1,"cloud in range");
        byte[] ga=new byte[Apt.VIDEO],gb=new byte[Apt.VIDEO];for(int k=0;k<Apt.VIDEO;k++){ga[k]=(byte)(k*255/(Apt.VIDEO-1));gb[k]=(byte)(255-k*255/(Apt.VIDEO-1));}
        var tele=new byte[Apt.TELE];
        var line=new Apt.Line(ga,gb,tele);
        var good=Apt.demodulate(Apt.modulate(line,1,34,new java.util.SplittableRandom(7)),1);
        t(good!=null,"sync locks at 34 dB");same(good.tele().length,Apt.TELE);
        int worst=0;double sum=0;for(int k=0;k<Apt.VIDEO;k++){int e=Math.abs(Byte.toUnsignedInt(good.a()[k])-Byte.toUnsignedInt(ga[k]));worst=Math.max(worst,e);sum+=e;}
        t(sum/Apt.VIDEO<=4,"mean video error within 4 levels, got "+sum/Apt.VIDEO);
        t(worst<=40,"worst video error within 40 levels, got "+worst);
        t(Apt.demodulate(Apt.modulate(line,1,-20,new java.util.SplittableRandom(7)),1)==null,"no sync at -20 dB, line dropped");
        same(Apt.SYNC*2+Apt.VIDEO*2+Apt.TELE+Apt.SPACE,Apt.LINE);
        same(Signal.pixel(0,0,90,0,false),0x1A1A1A);
        var scan=new Images.Scan(BlockPos.ZERO,123);
        var img=scan.decode("fixture");same(img.missingRows(),Signal.SIZE);same(img.missingPixels(),Signal.SIZE*Signal.SIZE);same(img.pixel(0,0),0x792248);
        var output=new BufferedImage(2,2,BufferedImage.TYPE_INT_RGB);output.setRGB(0,0,img.pixel(2,0));var bytes=new ByteArrayOutputStream();t(ImageIO.write(output,"PNG",bytes),"PNG writer available");
        same(ImageIO.read(new ByteArrayInputStream(bytes.toByteArray())).getRGB(0,0)&0xffffff,0x792248);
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
        var line=new Apt.Line(g,ib,new byte[Apt.TELE]);
        double hardSn=RecordingRules.rowSnr(false,false,30.0);
        t(Apt.demodulate(Apt.modulate(line,1,hardSn,new java.util.SplittableRandom(9)),1)==null,"rows sampled during hard link outage lose APT sync instead of rendering fake clean image");
        // Gallery page math.
        same(RecordingRules.pageCount(0,8),1);same(RecordingRules.pageCount(17,8),3);
        same(RecordingRules.clampPage(-5,17,8),0);same(RecordingRules.clampPage(99,17,8),2);same(RecordingRules.clampPage(1,17,8),1);
        // Stale background save completions never overwrite an active recording or newer save's status.
        t(!RecordingRules.mayUpdateStatus(true,true)&&!RecordingRules.mayUpdateStatus(false,false)&&RecordingRules.mayUpdateStatus(true,false),"status overwrite guard for concurrent saves and active recordings");
        t(!RecordingRules.advanceRowsDuringOutage(1000)&&RecordingRules.advanceRowsDuringOutage(-1),"hard outage pauses row advancement while healthy/fade advances");
        same(RecordingRules.outagePauseShiftMs(1000, 3500), 2500L);same(RecordingRules.outagePauseShiftMs(-1, 3500), 0L);same(RecordingRules.outagePauseShiftMs(5000, 3000), 0L);
    }
    public static void main(String[] args) throws Exception{orbit();circuits();signal();recordingRules();System.out.println("HamRadio-wxsat: "+checks+" offline assertions passed (no game process)");}
}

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
        for(String mode:List.of("APT","LRPT","HRIT")){var s=Signal.sample(mode,23,12,0,1_024_000,24,5);same(s.spectrum().length,64);same(s.pcm().length,960);}
        t(Math.abs(Geo.latOf(0)-39.90)<1e-9,"world origin is Beijing latitude");
        t(Math.abs(Geo.lonOf(0)-116.41)<1e-9,"world origin is Beijing longitude");
        t(Geo.latOf(-1000)<39.90&&Math.abs(Geo.latOf(-1000)-39.90+0.008983)<1e-4,"z=-1000 is 1 km south of Beijing");
        t(Geo.lonOf(1000)>116.41,"x=+1000 is east");
        t(Math.abs(Geo.zOf(Geo.latOf(-731))-(-731))<1e-6,"latitude round-trip");
        t(Math.abs(Geo.xOf(Geo.lonOf(420))-420)<1e-6,"longitude round-trip");
        var off=Geo.offset(39.90,116.41,1000,0);t(Math.abs(off[0]-Geo.latOf(1000))<1e-9,"1 km north is z=+1000");t(Math.abs(Geo.offset(39.90,116.41,-1000,0)[0]-Geo.latOf(-1000))<1e-9,"1 km south is z=-1000");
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
    public static void main(String[] args) throws Exception{orbit();circuits();signal();System.out.println("HamRadio-wxsat: "+checks+" offline assertions passed (no game process)");}
}

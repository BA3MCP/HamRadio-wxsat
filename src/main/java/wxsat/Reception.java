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
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import radio.WxParent;
import static wxsat.Catalog.*;
import static wxsat.WxEntity.*;

final class Reception {
    record Path(List<At> devices,List<Wiring.Supply> supplies,List<Hop> rf,At aerial,At sdr,boolean reverse){}
    record Hop(At stage,Link wire,boolean backwards){}
    record Lock(String reason,double snr,double error,double dbm,double doppler,double noise,At antenna,Wiring.Budget budget,List<String> lines){
        boolean ok(){return reason.isEmpty();}
        /** Low SNR below decode threshold is a propagation fade handled per row, not a hard wiring/power/RF failure. */
        boolean signalFade(){return reason!=null&&reason.startsWith("信噪比不足");}
    }
    record Tune(long hz,int rate,int gain,String polar,boolean bias,boolean doppler,int sdr){}
    static final class Search {String reason="找不到有效的天线 → SDR → 电脑路径";int remaining=144;}
    static Lock fail(String why){return new Lock(why,-40,0,-140,0,8,null,null,List.of());}
    record DataPath(At sdr,List<At> data,int host,boolean installed,double digital){}
    static Lock evaluate(ServerLevel l,At pc,Orbits.Sat sat,Orbits.Look look,Tune tune){
        if(pc.u().failed)return fail("电脑故障：潜行持铁锭右键修复");
        var power=new Wiring.Budget();if(!power.add(l,pc,pc.u().model().watts()))return fail(power.problem);
        if(look==null)return fail("轨道资料缺失或已过期");if(look.el()<=0)return fail("卫星在地平线以下");
        if(!Orbits.transmitterOnAir(sat,Orbits.now()))return fail("该星下行发射机处于停播窗口（非天线故障；可在 realism.properties 关闭 realistic_schedule）");
        if(tune.rate()<sat.width()*2)return fail("采样率不足：最低 "+sat.width()*2+" 样本/秒");
        Search q=new Search();List<DataPath> receivers=new ArrayList<>();
        for(int i=USB1;i<=USB2;i++)if(pc.e().units[i]!=null)receivers.add(new DataPath(new At(pc.e(),i,pc.e().units[i]),List.of(),i-USB1,true,0));
        for(int i=0;i<=2;i++)findData(l,pc,i,List.of(),new HashSet<>(),q,receivers,i,0);
        if(receivers.isEmpty())return fail("无 SDR：安装 USB 棒或连接塔顶 SDR");
        Lock result=null;
        for(var d:receivers){
            if(tune.sdr()>0&&d.host()!=tune.sdr()-1)continue;
            var sdr=d.sdr();if(!sdr.u().enabled||sdr.u().failed){q.reason="SDR 已关闭或损坏";continue;}
            var rf=new ArrayList<Hop>();At ant=findRf(l,sdr,0,rf,new HashSet<>(),q);
            if(ant==null)continue;
            Lock test=calculate(l,pc,d,ant,rf,sat,look,tune);
            if(result==null||test.ok()&&!result.ok()||test.ok()==result.ok()&&test.snr()>result.snr())result=test;
        }
        return result==null?fail(q.reason):result;
    }
    private static void findData(ServerLevel l,At d,int index,List<At> trail,Set<Ref> seen,Search q,List<DataPath> out,int host,double digital){
        if(q.remaining--<=0||seen.size()>12||!seen.add(d.ref())||d.u().failed||!d.u().enabled)return;
        var b=Wiring.peer(l,d,index);
        if(b!=null){
            var lk=d.u().links.get(index);double dd=digital+(lk==null?0:Wiring.digital(lk));
            var id=b.u().id;if(id.equals("sdr_node")||id.equals("sdr_dongle"))out.add(new DataPath(b,List.copyOf(trail),host,false,dd));
            else if(id.equals("usb_hub")||id.equals("sbc")){
                var more=new ArrayList<>(trail);more.add(b);int from=id.equals("usb_hub")?1:0,to=id.equals("usb_hub")?5:2;
                for(int j=from;j<to;j++)findData(l,b,j,more,seen,q,out,host,dd);
            }
        }seen.remove(d.ref());
    }
    private static At findRf(ServerLevel l,At from,int input,List<Hop> route,Set<Ref> seen,Search q){
        if(q.remaining--<=0||seen.size()>36||!seen.add(from.ref()))return null;
        var lk=from.u().links.get(input);At peer=Wiring.peer(l,from,input);
        if(lk==null||peer==null||Wiring.LINES.get(lk.line()).medium()!=Medium.RF){q.reason="同轴断开、端口不匹配或区块未加载："+from.u().model().zh();return null;}
        if(lk.line().equals("hardline_reel")&&!Wiring.support(l,from.ref().pos(),peer.ref().pos())){q.reason="馈管支架缺失或区块未加载";return null;}
        if(peer.u().failed||!peer.u().enabled){q.reason="链路设备关闭或故障："+peer.u().model().zh();return null;}
        if(peer.u().model().antenna()){route.add(new Hop(peer,lk,false));return peer;}
        String id=peer.u().id;
        if(!(id.startsWith("inline_")||Set.of("mast_box","lightning_arrestor","splitter2","coax_switch").contains(id))){q.reason="射频链路未到天线";return null;}
        boolean rev=Wiring.port(peer,lk.port()).role()==Role.IN;
        int upstream=rev?1:0;
        if(id.equals("splitter2")&&rev){q.reason="功分器输出不可反接为输入";return null;}
        if(id.equals("coax_switch")){
            if(rev){q.reason="同轴切换器方向接反";return null;}upstream=peer.u().setting%2;
        }
        route.add(new Hop(peer,lk,rev));return findRf(l,peer,upstream,route,seen,q);
    }
    static double alignment(double az,double el,Orbits.Look aim){
        double a=Math.toRadians(el),b=Math.toRadians(aim.el());return Math.toDegrees(Math.acos(Math.clamp(Math.sin(a)*Math.sin(b)+Math.cos(a)*Math.cos(b)*Math.cos(Math.toRadians(aim.az()-az)),-1,1)));
    }
    static double noiseFactor(double accum,double gain,double next){return accum+(next-1)/Math.max(1e-6,gain);}
    static double pow(double db){return Math.pow(10,db/10);}
    private static Lock calculate(ServerLevel l,At pc,DataPath path,At antenna,List<Hop> route,Orbits.Sat sat,Orbits.Look look,Tune tune){
        var ant=antenna.u();var spec=ant.model();var sdr=path.sdr();var budget=new Wiring.Budget();
        double mhz=sat.hz()/1e6;var lines=new ArrayList<String>();
        if(mhz<spec.lowMHz()||mhz>spec.highMHz())return fail("天线频段不匹配："+spec.zh());
        if(spec.feeder()&&ant.feed.isEmpty())return fail("抛物面尚未装入馈源");
        if(!clear(l,antenna.e(),look.az(),look.el()))return fail("天线方向被遮挡或前方区块未加载");
        if(!budget.add(l,pc,60))return fail(budget.problem);
        for(var a:path.data())if(!budget.add(l,a,a.u().model().watts()))return fail(budget.problem);
        if(sdr.u().id.equals("sdr_node")&&!budget.add(l,sdr,2.5))return fail(budget.problem);
        double az=ant.az,el=ant.el;
        var rot=rotator(l,antenna.e());if(rot!=null){az=rot.u().az;el=rot.u().el;}
        double degrees=spec.beam()<180?alignment(az,el,look):0;
        if(spec.beam()<80&&degrees>spec.beam()*1.6)return fail(String.format(Locale.ROOT,"天线未对准，误差 %.1f°，波束 %.1f°",degrees,spec.beam()));
        double effGain=spec.gain()-Math.min(27,12*Math.pow(degrees/Math.max(5,spec.beam()),2));
        double pol=polarLoss(spec.polar(),sat.polar(),degrees)+polarLoss(tune.polar(),sat.polar(),degrees*.5)*.45;
        double swrEst=estimatedSwr(spec,sat.hz()),gEst=(swrEst-1)/(swrEst+1);
        double mismatchDb=-10*Math.log10(Math.max(.2,1-gEst*gEst)),coaxSwrFactor=1+.12*(swrEst-1);
        double fs=32.45+20*Math.log10(mhz)+20*Math.log10(Math.max(1,look.km()));
        double sky=l.isRaining()&&mhz>1000?.18/Math.max(.17,Math.sin(Math.toRadians(look.el()))):0;
        double input=sat.eirp()+effGain-pol-mismatchDb-fs-sky,dbm=input,net=1,factor=1;
        double[] intRaw=WxParent.interferenceSources(l,antenna.e().getBlockPos(),sat.hz());
        double[] intCur=new double[intRaw.length/2];
        for(int k=0;k<intCur.length;k++)intCur[k]=intRaw[2*k+1]+effGain-3.0; // antenna gain on interferer + circular/linear polarization mismatch
        long carrier=sat.hz();double doppler=look.doppler();
        lines.add(String.format(Locale.ROOT,"%s %.1f dBi，偏轴 %.1f°，极化损失 %.1f dB",spec.zh(),effGain,degrees,pol));
        if(mismatchDb>0.12)lines.add(String.format(Locale.ROOT,"天线端失配 −%.2f dB（估算驻波 %.2f，馈线驻波损耗 ×%.2f）",mismatchDb,swrEst,coaxSwrFactor));
        boolean[] biased=new boolean[route.size()];boolean dc=tune.bias();
        for(int i=0;i<route.size();i++){
            var stage=route.get(i);var u=stage.stage.u();
            if(u.id.equals("inline_dcblock")||stage.backwards())dc=false;
            if(u.id.equals("inline_bias")){if(!budget.add(l,stage.stage,1))return fail(budget.problem);dc=u.enabled&&!stage.backwards();}
            if(u.id.equals("inline_lna")||u.id.equals("mast_box"))biased[i]=dc;
        }
        for(int i=route.size()-1;i>=0;i--){
            var h=route.get(i);var stage=h.stage;var u=stage.u();String id=u.id;
            long bpfCentre=0;double bpfBw=1;
            double gain=0,nf=0;
            if(!u.model().antenna()){
                if(id.equals("inline_lna")||id.equals("mast_box")){
                    boolean powered=biased[i];if(id.equals("mast_box")&&u.setting==1)powered|=budget.add(l,stage,1);
                    if(powered&&id.equals("inline_lna")){
                        for(int j=i-1;j>=0;j--)if(route.get(j).stage.u().id.equals("inline_bias")){if(!budget.add(l,route.get(j).stage,.5))return fail(budget.problem);break;}
                    }
                    gain=powered?(carrier<250_000_000L?18:20):-4;nf=powered?.8:4;
                    if(!powered)lines.add(u.model().zh()+" 未获得偏置");
                    if(id.equals("mast_box")&&u.setting==2){gain=-.8;nf=.8;}
                }else if(id.equals("inline_bpf")){
                    long[] centers={137_500_000L,137_900_000L,1_687_100_000L,1_694_100_000L};
                    int preset=Math.floorMod(u.setting,4);long centre=centers[preset];double bw=preset<2?3e6:4e6;
                    // 4th-order Butterworth bandpass skirt, ~0.9 dB insertion loss, 42 dB stopband limit.
                    double ratio=Math.abs(carrier+doppler-centre)/(bw/2);
                    gain=Blocking.bpfGainDb((long)Math.round(carrier+doppler),centre,bw);nf=-gain;
                    bpfCentre=centre;bpfBw=bw;
                }else if(id.equals("inline_att")){gain=-new int[]{3,6,10,20}[u.setting];nf=-gain;}
                else if(id.equals("inline_down")){
                    if(!budget.add(l,stage,2))return fail(budget.problem);
                    gain=-8;nf=8;if(!h.backwards()&&carrier>=1_650_000_000L&&carrier<=1_750_000_000L)carrier-=1_557_000_000L+u.setting*1000L;
                }else if(id.equals("coax_switch")){if(!budget.add(l,stage,1))return fail(budget.problem);gain=-1;nf=1;}
                else if(id.equals("splitter2")){gain=-3.5;nf=3.5;}
                else if(id.equals("inline_dcblock")||id.equals("lightning_arrestor")){gain=-.45;nf=.45;}
                if(h.backwards()){gain-=12;nf+=12;lines.add(u.model().zh()+"：方向接反");}
                factor=noiseFactor(factor,net,pow(nf));net*=pow(gain);dbm+=gain;lines.add(String.format(Locale.ROOT,"%s %+.1f dB",u.model().zh(),gain));
                for(int k=0;k<intCur.length;k++)intCur[k]+=id.equals("inline_bpf")?Blocking.bpfGainDb((long)intRaw[2*k],bpfCentre,bpfBw):gain;
            }
            double loss=Wiring.loss(h.wire,carrier/1e6)*coaxSwrFactor;factor=noiseFactor(factor,net,pow(loss));net*=pow(-loss);dbm-=loss;
            for(int k=0;k<intCur.length;k++)intCur[k]-=loss;
            lines.add(String.format(Locale.ROOT,"%s %d 格 −%.2f dB",h.wire.line().equals("hardline_reel")?"馈管":"软同轴",h.wire.length(),loss));
        }
        double data=path.digital();
        if(data>0){factor=noiseFactor(factor,net,pow(data));net*=pow(-data);dbm-=data;lines.add(String.format(Locale.ROOT,"数字链路超长 −%.2f dB（USB 抖动 / 网线码率）",data));}
        factor=noiseFactor(factor,net,pow(sdr.u().id.equals("sdr_node")?2.3:3.5));
        double desenseDb=Blocking.snrPenalty(intCur);
        double nf=10*Math.log10(factor),noiseFloor=WxParent.noiseFloorDbm(sat.hz(),sat.width()),snr=input-(noiseFloor+nf)-desenseDb,err=carrier+doppler-(tune.hz()+(tune.doppler()?doppler:0));
        if(desenseDb>=0.5)lines.add(String.format(Locale.ROOT,"带外强台前端阻塞：SNR 恶化 %.1f dB（建议靠近天线串 inline_bpf 滤除或避开强台频率）",desenseDb));
        else if(intCur.length>0)lines.add("带外强干扰已被链路衰减/滤波压制（阻塞恶化 < 0.5 dB）");
        String reason="";double bwLimit=(tune.rate()-sat.width())/2.;
        if(Math.abs(err)>Math.min(bwLimit,Math.max(2500,sat.width()*.24)))reason="载波未在解调通带：请调谐或开启多普勒校正";
        else if(dbm+tune.gain()>-32)reason="ADC 过载：降低增益或串接衰减器";
        else if(tune.gain()<8&&dbm< -100)reason="增益过低：请提高 SDR 增益";
        else if(snr<sat.threshold())reason=String.format(Locale.ROOT,"信噪比不足（%.1f / %.1f dB）",snr,sat.threshold());
        return new Lock(reason,snr,err,dbm,doppler,nf,antenna,budget,lines);
    }
    static double polarLoss(String actual,String expected){return polarLoss(actual,expected,0);}
    /** Polarization mismatch loss including off-axis axial-ratio degradation for circular feeds. */
    static double polarLoss(String actual,String expected,double offAxis){
        boolean c1="RHCP".equals(actual)||"LHCP".equals(actual),c2="RHCP".equals(expected)||"LHCP".equals(expected);
        if(c1&&c2){
            if(!actual.equals(expected))return Math.max(7,22-.35*Math.max(0,offAxis));
            return Math.min(1.5,Math.max(0,offAxis)*.012);
        }
        if(actual.equals(expected))return 0;
        return 3;
    }
    static double estimatedSwr(Catalog.Model spec,long hz){
        double mhz=hz/1e6,c=(spec.lowMHz()+spec.highMHz())/2.0,span=Math.max(1,(spec.highMHz()-spec.lowMHz())/2.0);
        double off=Math.min(2.5,Math.abs(mhz-c)/span);
        return 1.12+1.25*off*off*off;
    }
    static At rotator(ServerLevel l,WxEntity antenna){
        BlockPos p=antenna.getBlockPos().below();if(!l.hasChunkAt(p)||!(l.getBlockEntity(p) instanceof WxEntity d))return null;
        var u=d.units[MAIN];return u!=null&&u.id.equals("rotator")&&!u.failed?new At(d,MAIN,u):null;
    }
    static boolean clear(ServerLevel l,WxEntity a,double az,double el){
        if(el<=0)return false;double elRad=Math.toRadians(el),azRad=Math.toRadians(az);
        var u=a.units[MAIN];if(u==null)return false;var origin=Vec3.atCenterOf(a.getBlockPos()).add(0,Math.max(0,u.model().height()-.75),0);
        var v=new Vec3(Math.sin(azRad)*Math.cos(elRad),Math.sin(elRad),-Math.cos(azRad)*Math.cos(elRad));
        BlockPos last=null;for(double d=.55;d<=18;d+=.55){var q=BlockPos.containing(origin.add(v.scale(d)));if(q.equals(last))continue;last=q;
            if(!l.isInWorldBounds(q))continue;if(!l.hasChunkAt(q))return false;
            if(l.getBlockEntity(q) instanceof WxEntity e&&(e==a||e.belongs(a)))continue;
            if(!l.getBlockState(q).getCollisionShape(l,q).isEmpty())return false;
        }return true;
    }
    static boolean rotationClear(ServerLevel l,WxEntity a,double az,double el){
        var model=a.units[MAIN].model();double yaw=Math.toRadians(az),tilt=Math.toRadians(el);
        var forward=new Vec3(Math.sin(yaw)*Math.cos(tilt),Math.sin(tilt),-Math.cos(yaw)*Math.cos(tilt));
        var across=new Vec3(Math.cos(yaw),0,Math.sin(yaw));var up=across.cross(forward);
        var p=Vec3.atBottomCenterOf(a.getBlockPos()).add(0,Math.max(.5,model.height()-.67)*.66,0);
        boolean dish=model.id().startsWith("dish")||model.id().startsWith("grid");
        double radius=dish?model.width()*.25:Math.min(1.02,model.width()*.28);
        for(int i=0;i<12;i++){
            double ang=i*Math.PI/6;var at=dish?p.add(across.scale(Math.cos(ang)*radius)).add(up.scale(Math.sin(ang)*radius))
                :p.add(across.scale(Math.sin(ang)*radius)).add(forward.scale(Math.cos(ang)*radius));
            var q=BlockPos.containing(at);if(!l.isInWorldBounds(q)||!l.hasChunkAt(q))return false;
            if(l.getBlockEntity(q) instanceof WxEntity e&&(e==a||e.belongs(a)||e.getBlockPos().equals(a.getBlockPos().below())&&e.units[MAIN]!=null&&e.units[MAIN].id.equals("rotator")))continue;
            if(!l.getBlockState(q).getCollisionShape(l,q).isEmpty())return false;
        }return true;
    }
    static boolean grounded(ServerLevel l,At a){
        for(int i=0;i<a.u().model().ports().size();i++)if(a.u().model().ports().get(i).medium()==Medium.EARTH){At b=Wiring.peer(l,a,i);if(b!=null&&b.u().id.equals("ground_rod")&&!b.u().failed)return true;}return false;
    }
    private Reception(){}
}

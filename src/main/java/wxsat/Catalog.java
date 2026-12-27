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

public final class Catalog {
    public enum Medium { RF, USB, LAN, DC, AUDIO, EARTH }
    public enum Role { IN, OUT, BOTH }
    public record Port(String label, Medium medium, String plug, Role role) {}
    public record Model(String id,String en,String zh,int width,int depth,int height,double watts,boolean compact,boolean itemOnly,
                        double lowMHz,double highMHz,double gain,double beam,String polar,List<Port> ports) {
        public boolean antenna(){return lowMHz>0;}
        public boolean feeder(){return id.startsWith("dish")&&!id.equals("dish_fixed");}
    }
    public static final Map<String,Model> MODELS=new LinkedHashMap<>();
    public static final Set<String> ADAPTERS=Set.of("sma_n_adapter","sma_bnc_adapter","n_sma_adapter");
    public static final Set<String> CABLES=Set.of("hardline_reel","usb_cable","lan_cable","audio_cable","ground_wire");
    static Port p(String n,Medium t,Role r){return new Port(n,t,t.name(),r);}
    static Port rf(String n,String plug,Role r){return new Port(n,Medium.RF,plug,r);}
    static Port sma(String n,Role r){return rf(n,"SMA",r);}
    static final Role IN=Role.IN, OUT=Role.OUT, BOTH=Role.BOTH;
    static final Port DC=p("DC",Medium.DC,IN), GND=p("接地",Medium.EARTH,BOTH);
    static void ant(String id,String en,String zh,int w,int d,int h,double low,double high,double gain,double beam,String pol,String plug){
        MODELS.put(id,new Model(id,en,zh,w,d,h,0,false,false,low,high,gain,beam,pol,List.of(rf("RF OUT",plug,OUT))));
    }
    static void dev(String id,String en,String zh,double watts,boolean half,Port... ports){MODELS.put(id,new Model(id,en,zh,1,1,1,watts,half,false,0,0,0,0,"",List.of(ports)));}
    static void gear(String id,String en,String zh){MODELS.put(id,new Model(id,en,zh,1,1,1,0,false,true,0,0,0,0,"",List.of()));}
    static void inline(String suffix,String en,String zh,double watts,Port... more){var ps=new ArrayList<>(List.of(sma("IN",IN),sma("OUT",OUT)));ps.addAll(List.of(more));dev("inline_"+suffix,en,zh,watts,true,ps.toArray(Port[]::new));}
    static {
        ant("qfh","QFH quadrifilar helix","QFH 四臂螺旋",1,1,2,135,140,1,180,"RHCP","SMA");
        ant("turnstile","Crossed dipole","交叉偶极",2,1,2,135,140,2.5,150,"RHCP","SMA");
        ant("v_dipole","V dipole","V 型偶极",2,1,2,135,140,2.1,105,"LINEAR","SMA");
        ant("yagi137","137 MHz five-element Yagi","137 五单元八木",3,1,2,134,141,8.5,55,"LINEAR","SMA");
        ant("lpda137","137 MHz log-periodic","137 对数周期天线",4,1,2,125,152,6,70,"LINEAR","SMA");
        ant("helix137","137 MHz five-turn helix","137 五圈螺旋",1,1,3,135,141,8,45,"RHCP","SMA");
        ant("helix1700","L-band seven-turn helix","1.7G 七圈螺旋",1,1,2,1660,1740,13,30,"RHCP","SMA");
        ant("grid12","1.2 m grid dish","1.2 m 格栅盘",2,2,2,1660,1740,23.5,10,"RHCP","N");
        ant("grid18","1.8 m grid dish","1.8 m 格栅盘",3,3,2,1660,1740,27,7,"RHCP","N");
        ant("dish18","1.8 m parabolic dish","1.8 m 抛物面盘",3,3,2,1660,1740,27.9,6.5,"RHCP","N");
        ant("dish24","2.4 m parabolic dish","2.4 m 抛物面盘",4,4,3,1660,1740,30.4,4.9,"RHCP","N");
        ant("dish30","3.0 m parabolic dish","3.0 m 抛物面盘",5,5,3,1660,1740,32.3,3.9,"RHCP","N");
        ant("dish_fixed","1.0 m offset dish","1.0 m 固定小盘",2,2,2,1690,1710,22.7,6,"LINEAR","N");
        ant("horn","Horn antenna","喇叭天线",1,1,1,1650,1750,15,40,"LINEAR","SMA");
        ant("cantenna","Can waveguide","罐式波导",1,1,1,1650,1750,10,60,"RHCP","SMA");
        dev("station_pc","Ground station computer","地面站电脑",60,false,p("USB 1",Medium.USB,IN),p("USB 2",Medium.USB,IN),p("LAN",Medium.LAN,IN),DC,p("AUDIO OUT",Medium.AUDIO,OUT));
        dev("sbc","Mast computer","塔顶小主机",8,false,p("USB 1",Medium.USB,IN),p("USB 2",Medium.USB,IN),p("LAN OUT",Medium.LAN,OUT),DC);
        dev("sdr_node","Mast SDR","塔顶 SDR",2.5,true,rf("RF IN","N",IN),p("USB OUT",Medium.USB,OUT),DC);
        dev("sdr_dongle","SDR dongle","SDR 棒",1,true,sma("RF IN",IN),p("USB OUT",Medium.USB,OUT));
        dev("speaker","Speaker","扬声器",5,false,p("AUDIO IN",Medium.AUDIO,IN),DC);
        dev("mast_box","Mast enclosure","塔顶盒",0,false,sma("RF IN",IN),sma("RF OUT",OUT),DC,GND);
        dev("usb_hub","USB hub","USB 集线器",2,false,p("USB UP",Medium.USB,OUT),p("USB DOWN 1",Medium.USB,IN),p("USB DOWN 2",Medium.USB,IN),p("USB DOWN 3",Medium.USB,IN),p("USB DOWN 4",Medium.USB,IN),DC);
        gear("headphones","Headphones","耳机");inline("lna","Low-noise amplifier","低噪放",.5);inline("bpf","Band-pass filter","带通滤波器",0);inline("att","Attenuator","衰减器",0);inline("dcblock","DC blocker","隔直器",0);inline("down","Downconverter","下变频器",2,DC);inline("bias","Bias tee","偏置器",1,DC);
        dev("splitter2","Two-way splitter","二功分器",0,true,sma("IN",IN),sma("OUT 1",OUT),sma("OUT 2",OUT));
        dev("coax_switch","A/B coax switch","同轴切换器",1,true,sma("IN A",IN),sma("IN B",IN),sma("OUT",OUT),DC);
        dev("mast","Mast section","桅杆",0,false);dev("mast_bracket","Mast bracket","桅杆支架",0,false);dev("tripod","Tripod","三脚架",0,false);dev("rotator","Azimuth/elevation rotator","云台",20,false,DC);
        dev("ground_rod","Ground rod","接地棒",0,false,GND,GND,GND,GND);dev("lightning_arrestor","Lightning arrestor","避雷器",0,false,sma("IN",IN),sma("OUT",OUT),GND);
        for(String[] x:new String[][]{{"feed_septum","Septum feed","隔板圆极化馈源"},{"feed_helix","Helix feed","螺旋馈源"},{"sma_n_adapter","SMA to N adapter","SMA 转 N"},{"sma_bnc_adapter","SMA to BNC adapter","SMA 转 BNC"},{"n_sma_adapter","N to SMA adapter","N 转 SMA"},{"hardline_reel","Hardline reel","馈管卷盘"},{"usb_cable","USB cable","USB 线"},{"lan_cable","LAN cable","网线"},{"audio_cable","Audio cable","音频线"},{"ground_wire","Ground wire","接地线"}}) gear(x[0],x[1],x[2]);
    }
    private Catalog(){}
}

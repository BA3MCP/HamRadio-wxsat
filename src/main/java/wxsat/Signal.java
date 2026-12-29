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

/** A bounded game-only baseband and a game-only scan-line frame; intentionally not an SDR protocol decoder. */
final class Signal {
    static final int SIZE=80, BINS=64, PCM=960;
    static final byte MISSING=(byte)255;
    record Frame(int row,byte[] visible,byte[] infrared,byte[] color,int check){}
    record Result(byte[] spectrum,byte[] pcm){}
    static Frame encode(int row,byte[] a,byte[] b,byte[] c){return new Frame(row,a,b,c,checksum(row,a,b,c));}
    static boolean valid(Frame f){return f!=null&&f.visible.length==SIZE&&f.infrared.length==SIZE&&f.color.length==SIZE&&f.check==checksum(f.row,f.visible,f.infrared,f.color);}
    private static int checksum(int row,byte[] a,byte[] b,byte[] c){var crc=new java.util.zip.CRC32();crc.update(row);crc.update(a);crc.update(b);crc.update(c);return (int)crc.getValue();}
    static Frame transmit(Frame f,double margin,long seed){
        if(margin<-2)return null;double error=.23*Math.exp(-Math.max(0,margin)/3.1);
        var random=new SplittableRandom(seed);if(random.nextDouble()>=error)return f;
        byte[] altered=f.visible.clone();altered[random.nextInt(SIZE)]^=8;return new Frame(f.row,altered,f.infrared,f.color,f.check);
    }
    static Result sample(String mode,long seed,double snr,double carrierOffset,int sampleRate,int gain,int data){
        var random=new SplittableRandom(seed);double strength=Math.clamp(Math.pow(10,snr/30)*.18,0,.84),phase0=(seed%17)*.14;
        byte[] pcm=new byte[PCM], spectrum=new byte[BINS];double[] r=new double[BINS],im=new double[BINS];
        double shift=Math.clamp(carrierOffset/Math.max(1,sampleRate),-.48,.48);boolean apt=mode.equals("APT"),hrit=mode.equals("HRIT");
        for(int i=0;i<PCM;i++){
            double time=i/48000.;int symbol=(data>>(i/(apt?120:hrit?5:11)&7))&1;
            double carrier=2*Math.PI*((apt?2400:hrit?4180:3250)*time+shift*i)+phase0;
            double modulation=apt?(symbol==0?.48:1):1;double phase=apt?0:(symbol==0?0:Math.PI);
            double audio=Math.sin(carrier+phase)*strength*modulation+(random.nextDouble()*2-1)*Math.max(.04,.48-strength*.38);
            pcm[i]=(byte)Math.round(Math.clamp(audio*(.6+gain/50.),-1,1)*105);
            if(i<BINS){double theta=2*Math.PI*shift*i+phase0+phase;double window=.5-.5*Math.cos(2*Math.PI*i/(BINS-1));r[i]=(Math.cos(theta)*strength*modulation+(random.nextDouble()*2-1)*.23)*window;im[i]=(Math.sin(theta)*strength*modulation+(random.nextDouble()*2-1)*.23)*window;}
        }
        for(int k=0;k<BINS;k++){
            double re=0,ii=0;int bin=k-BINS/2;
            for(int i=0;i<BINS;i++){double t=-2*Math.PI*bin*i/BINS,c=Math.cos(t),s=Math.sin(t);re+=r[i]*c-im[i]*s;ii+=r[i]*s+im[i]*c;}
            spectrum[k]=(byte)Math.round(Math.clamp((20*Math.log10(1e-6+Math.hypot(re,ii)/(BINS/2.0))+55)/55,0,1)*100);
        }return new Result(spectrum,pcm);
    }
    static boolean audible(boolean hasSound,double snr,int squelch){return hasSound&&snr>=squelch;}
    static int pixel(int mode,int v,int temp,int land,boolean missingLine){
        if(missingLine)return 0x792248;if(v==255||temp==255)return 0x602B82;if(v==0&&mode!=2)return 0x1A1A1A;
        if(mode==0)return (v<<16)|(v<<8)|v;
        if(mode==2){int f=255-temp;return (Math.clamp(f*2,0,255)<<16)|(Math.clamp(238-Math.abs(f-124)*2,0,255)<<8)|Math.clamp(275-f,0,255);}
        return switch(land){case 1->((v/4)<<16)|((v/2+12)<<8)|Math.min(255,v+42);case 2->((v*9/10)<<16)|((v*19/20)<<8)|v;
            case 3->(v<<16)|((v/4)<<8)|(v/9);case 4->((v/2)<<16)|(v<<8)|(v/2);case 5->(v<<16)|((v*4/5)<<8)|(v/2);default->((v*4/5)<<16)|((v*9/10)<<8)|(v*7/10);};
    }
    private Signal(){}
}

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

/** Game-only audio waveform generator, real-windowed FFT spectrum, and gallery colour palette. */
final class Signal {
    static final int SIZE=80, BINS=64, PCM=960;
    static final int RATE=48_000;
    private static final int FFT_N=1024;
    private static final int[] REV=new int[FFT_N];
    private static final double[] WCOS=new double[FFT_N/2], WSIN=new double[FFT_N/2], WINDOW=new double[FFT_N];
    static {
        for(int n=0;n<FFT_N;n++){
            REV[n]=Integer.reverse(n)>>>(32-Integer.numberOfTrailingZeros(FFT_N));
            WINDOW[n]=.5-.5*Math.cos(2*Math.PI*n/(FFT_N-1));
        }
        for(int n=0;n<FFT_N/2;n++){WCOS[n]=Math.cos(-2*Math.PI*n/FFT_N);WSIN[n]=Math.sin(-2*Math.PI*n/FFT_N);}
    }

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

    /**
     * Generates 20 ms of demodulated audio plus its real FFT magnitude spectrum.
     * APT is a 2.4 kHz AM subcarrier modulated by video level (15% black to 100% white); LRPT and HRIT
     * are filtered digital hiss with a residual carrier beat near the offset frequency.
     */
    static Result sample(String mode,long seed,double snr,double carrierOffset,int sampleRate,int gain,int data){
        var rnd=new SplittableRandom(seed);
        double[] wave=new double[FFT_N];
        byte[] pcm=new byte[PCM];
        boolean apt="APT".equals(mode),hrit="HRIT".equals(mode);
        double strength=Math.clamp(Math.pow(10,snr/28.0)*.22,.03,1.0);
        double noiseSigma=Math.max(.025,1.0/Math.pow(10,Math.max(-20,snr)/20.0))*strength*1.6;
        // Detuning shifts demodulated audio frequencies (subcarrier beat), shown as moving spectral peak.
        double tuneShift=Math.clamp(carrierOffset/Math.max(48_000.0,sampleRate)*24000.0,-1400,1400);
        double subHz=apt?2400+tuneShift*.65:0, beatHz=apt?0:(hrit?4180:3250)+tuneShift*.5;
        double phase=0,symbolPhase=0,lp1=0,lp2=0;
        double audioGain=Math.clamp(.55+gain/80.0,.5,1.6);
        for(int i=0;i<Math.max(PCM,FFT_N);i++){
            double out;
            if(apt){
                // 48 kHz monitor audio: 4160 APT pixels/s (2080 px per 0.5 s line, ~11.5 samples per pixel).
                // Sync A (39 px, 1040 Hz) sits at line start; Sync B (39 px, 832 Hz) starts at pixel 1040.
                int px=(int)((long)i*4160/RATE+Math.abs((int)(seed&63)))%Apt.LINE;
                double level=.15+.85*((data*(px+3)>>((px&3)*4))&31)/31.0;
                boolean sync=px<Apt.SYNC||(px>=Apt.HALF&&px<Apt.HALF+Apt.SYNC);
                if(sync)level=1.0;
                double sub=Math.sin(2*Math.PI*subHz*i/RATE)*strength*level;
                out=sub+rnd.nextGaussian()*noiseSigma;
            }else{
                // QPSK / BPSK noise band: band-limited Gaussian noise plus faint residual carrier beat.
                double g=rnd.nextGaussian();
                lp1+=.32*(g-lp1);lp2+=.08*(g-lp2);
                double band=lp1-lp2; // band-passed noise
                int symBits=(data>>(i/(hrit?3:9)&7))&15;
                double modPhase=(symBits&1)!=0?0:Math.PI;
                symbolPhase+=.021;
                double carrier=.10*strength*Math.sin(2*Math.PI*beatHz*i/RATE+symbolPhase*.0+modPhase*symbolPhase*.05);
                out=band*(.45+.55*strength)*2.2+carrier+rnd.nextGaussian()*noiseSigma*.35;
            }
            if(i<FFT_N)wave[i]=out;
            if(i<PCM){
                int v=(int)Math.round(Math.clamp(out*audioGain*1.5,-1,1)*96);
                pcm[i]=(byte)Math.max(-120,Math.min(120,v));
            }
        }
        byte[] spectrum=fftSpectrum(wave);
        return new Result(spectrum,pcm);
    }

    /** Hann-windowed radix-2 FFT aggregated into 64 bins spanning 0..12 kHz. */
    private static byte[] fftSpectrum(double[] wave){
        double[] re=new double[FFT_N],im=new double[FFT_N];
        for(int n=0;n<FFT_N;n++){re[REV[n]]=wave[n]*WINDOW[n];}
        for(int len=2;len<=FFT_N;len<<=1){
            int half=len>>1, step=FFT_N/len;
            for(int i=0;i<FFT_N;i+=len){
                for(int j=0,k=0;j<half;j++,k+=step){
                    double wr=WCOS[k],wi=WSIN[k];
                    double xr=re[i+j+half],xi=im[i+j+half];
                    double vr=xr*wr-xi*wi,vi=xr*wi+xi*wr;
                    re[i+j+half]=re[i+j]-vr;im[i+j+half]=im[i+j]-vi;
                    re[i+j]+=vr;im[i+j]+=vi;
                }
            }
        }
        double[] mag=new double[BINS];
        for(int b=0;b<BINS;b++){
            // BINS groups cover FFT bins 0..255 (0 to 12 kHz at 46.875 Hz per bin), 4 bins per group.
            double sum=0;for(int k=b*4;k<b*4+4;k++)sum+=Math.hypot(re[k],im[k]);
            mag[b]=sum/4.0;
        }
        // Reference the median bin instead of the per-frame maximum: normalising against the maximum blew
        // the noise floor up to full scale when the link is weak, rendering the spectrum as a full-height
        // dancing wall. With a median reference the floor stays pinned near 29% and a real carrier rises
        // to 100% only when it genuinely exceeds the noise by ~25 dB (strong APT subcarrier ≈ 31 dB).
        double[] sorted=mag.clone();java.util.Arrays.sort(sorted);
        double noise=Math.max(1e-9,sorted[BINS/2]);
        byte[] out=new byte[BINS];
        for(int b=0;b<BINS;b++){
            double db=20*Math.log10(Math.max(1e-9,mag[b]/noise));
            out[b]=(byte)Math.round(Math.clamp((db+10)/35.0,0,1)*100);
        }
        return out;
    }

    static boolean audible(boolean hasSound,double snr,int squelch){return hasSound&&snr>=squelch;}
    static int pixel(int mode,int v,int temp,int land,boolean missingLine){
        return Render.pixel(mode, v, temp, land, 0, false, missingLine, 10, 10, 100, 100, false, 0);
    }
    private Signal(){}
}

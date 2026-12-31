package wxsat;

/** Front-end blocking helpers shared by live reception and offline checks; uses parent RfFrontEnd public API. */
final class Blocking {
    /** 4th-order Butterworth bandpass response (dB), identical to the inline_bpf curve in Reception. */
    static double bpfGainDb(long freqHz,long centreHz,double bwHz){
        double ratio=Math.abs(freqHz-centreHz)/(bwHz/2.0);
        return Math.max(-42.0,-.9-10*Math.log10(1+Math.pow(ratio,8)));
    }
    /** Off-band blocking noise-rise penalty (dB SNR loss) from interference levels arriving at the SDR input. */
    static double snrPenalty(double[] levelsAtSdr){
        if(levelsAtSdr==null||levelsAtSdr.length==0)return 0;
        double s1=-300,s2=-300;
        for(double v:levelsAtSdr){if(v>s1){s2=s1;s1=v;}else if(v>s2)s2=v;}
        return radio.RfFrontEnd.blocking(radio.RfFrontEnd.Tier.HANDHELD,s1,s2,0).noiseRiseDb();
    }
    private Blocking(){}
}

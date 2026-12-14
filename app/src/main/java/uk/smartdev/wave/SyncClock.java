package uk.smartdev.wave;

import java.util.Arrays;

/** The picture follows the audible timeline. A deliberate seek replaces
 * all past samples and holds the target until its first sound is due. */
final class SyncClock {
    static final int MAX_DELAY=8000, RATE=44100, FRAME=1152;
    private final long[] times=new long[384], pts=new long[384];
    private final boolean[] playing=new boolean[384];
    private int size,head,anchor;
    private long version;

    static final class Picture {
        final int ms;
        final boolean moving;
        Picture(int ms,boolean moving){this.ms=ms;this.moving=moving;}
    }
    synchronized long version(){return version;}
    synchronized void reset(int position){
        version++;
        head=size=0;
        anchor=position;
    }
    synchronized boolean submit(long expected,long tick,long position,boolean moving){
        if(expected!=version)return false;
        push(tick,position,moving);
        return true;
    }
    synchronized void push(long tick,long position,boolean moving){
        times[head]=tick;pts[head]=position;playing[head]=moving;
        head=(head+1)%times.length;
        size=Math.min(times.length,size+1);
    }
    // Index from the oldest sample, even after the ring wraps. A long
    // delay used to scan hundreds of entries for every decoded picture.
    private int slot(int offset){return (head+times.length-size+offset)%times.length;}
    private int upperBound(long wanted){
        int lo=0,hi=size;
        while(lo<hi){
            int mid=(lo+hi)>>>1;
            if(times[slot(mid)]<=wanted)lo=mid+1;
            else hi=mid;
        }
        return lo;
    }
    synchronized Picture at(long now,int delay){
        long wanted=now-clamp(delay);
        int end=upperBound(wanted);
        if(end==0)return new Picture(anchor,false);
        int i=slot(end-1);
        long age=wanted-times[i];
        boolean active=playing[i]&&age<100;
        return new Picture((int)(pts[i]+(playing[i]?Math.min(26,age):0)),active);
    }
    // Only moving PCM counts. Connection silence and network waits
    // never start a timer. reset() invalidates all pending starts.
    synchronized long startsAt(long now,int delay){
        int offset=clamp(delay);
        for(int n=upperBound(now-offset);n<size;n++){
            int i=slot(n);
            if(playing[i])return times[i]+offset;
        }
        return 0;
    }
    static int clamp(int ms){return Math.max(0,Math.min(MAX_DELAY,ms));}

    // Time between releasing a decoded video frame and Android latching
    // it. Keep this separate from the user's speaker delay. Different
    // screens, refresh rates and decoders have different presentation costs.
    static final class Display {
        private final long[] stamp=new long[12],submitted=new long[12];
        private int index;
        private double latency=24;
        synchronized void submit(long ptsUs,long now){
            stamp[index]=ptsUs;submitted[index]=now;
            index=(index+1)%stamp.length;
        }
        synchronized void shown(long ptsUs,long now){
            for(int n=0;n<stamp.length;n++){
                int i=(index+stamp.length-1-n)%stamp.length;
                if(ptsUs!=stamp[i]||submitted[i]==0)continue;
                long elapsed=now-submitted[i];
                submitted[i]=0;
                // Ignore stale callbacks, including a surface coming back after a stall.
                if(elapsed>=0&&elapsed<100)latency+=.18*(elapsed-latency);
                return;
            }
        }
        synchronized int lead(){return Math.max(0,Math.min(60,(int)Math.round(latency)));}
    }

    // An isolated cue permits delays longer than a beat interval. Use three
    // trials, tolerate a stray tap and refuse inconsistent results.
    static int estimate(int[] samples){
        if(samples.length!=3)return -1;
        int[] s=samples.clone();
        Arrays.sort(s);
        if(s[0]<90||s[2]>MAX_DELAY+500||Math.min(s[1]-s[0],s[2]-s[1])>280)return -1;
        // Rough human reaction allowance. Always user-adjustable.
        return clamp(Math.round((s[1]-180)/10f)*10);
    }

    static final class Cue {
        private int sample;
        private boolean active;
        private long started=-1;
        synchronized void arm(){sample=0;started=-1;active=true;}
        synchronized void cancel(){active=false;started=-1;}
        synchronized long start(){return started;}
        // Only the stream gets a soft, tapered two-note pulse. No microphone.
        synchronized void mix(short[] pcm,long now){
            if(!active)return;
            if(started<0)started=now;
            for(int i=0;i<pcm.length;i+=2){
                if(sample>=RATE/5){active=false;break;}
                int k=sample%(RATE/10);
                double env=Math.min(1,Math.min(k,RATE/10-k)/400.0);
                short tone=(short)(4400*env*Math.sin(2*Math.PI*k*(sample<RATE/10?740:990)/RATE));
                pcm[i]=pcm[i+1]=tone;
                sample++;
            }
        }
    }

    /** Streaming linear sample-rate conversion. Keep the fractional phase and
     * previous sample across codec output buffers, including mono input. */
    static final class Converter {
        final int rate,channels;
        private int phase;
        private int l,r;
        private boolean first=true;
        Converter(int rate,int channels){
            if(rate<8000||rate>96000||channels<1||channels>2)throw new IllegalArgumentException("Choose a mono or stereo video.");
            this.rate=rate;this.channels=channels;
        }
        short[] convert(short[] pcm){
            if(pcm.length%channels!=0)throw new IllegalArgumentException("Incomplete PCM frame");
            int capacity=(int)((long)pcm.length/channels*RATE/rate+8);
            short[] out=new short[capacity*2];
            int n=0;
            for(int i=0;i<pcm.length;i+=channels){
                int nextL=pcm[i],nextR=pcm[i+channels-1];
                if(first){l=nextL;r=nextR;first=false;}
                while(phase<RATE){
                    out[n++]=(short)(l+(long)(nextL-l)*phase/RATE);
                    out[n++]=(short)(r+(long)(nextR-r)*phase/RATE);
                    phase+=rate;
                }
                phase-=RATE;
                l=nextL;r=nextR;
            }
            return n==out.length?out:Arrays.copyOf(out,n);
        }
    }
}

package uk.smartdev.wave;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Base64;
import java.util.function.LongConsumer;

/** In-memory audio from this screen's player only. Exactly one 44.1 kHz,
 * 16-bit stereo MP3 input block per packet. Never hold up the audio thread
 * waiting for a browser callback. Lose old blocks on a stall, then re-prime. */
final class WebPcm {
    static final int SAMPLES=SyncClock.FRAME*2, BYTES=SAMPLES*2, ENCODED=BYTES/3*4;
    static final int CAPACITY=6;
    private final LongConsumer submitted;
    private static final class Packet {
        final long time;
        final byte[] pcm;
        Packet(long tick,byte[] samples){time=tick;pcm=samples;}
    }
    private final ArrayDeque<Packet> pending=new ArrayDeque<>();
    private boolean running,closed;
    private long last=-1;
    private int read;
    private volatile long signal;
    WebPcm(LongConsumer callback){submitted=callback;}
    synchronized boolean offer(String message){
        if(closed||message==null||message.length()>ENCODED+18||message.length()<ENCODED+3||message.charAt(0)!='A')return false;
        int split=message.length()-ENCODED-1;
        if(message.charAt(split)!=':')return false;
        long stamp=0;
        for(int i=1;i<split;i++){
            int digit=message.charAt(i)-'0';
            if(digit<0||digit>9)return false;
            stamp=stamp*10+digit;
        }
        if(stamp<=last)return false;
        byte[] samples;
        try{samples=Base64.getDecoder().decode(message.substring(split+1));}
        catch(IllegalArgumentException e){return false;}
        if(samples.length!=BYTES)return false;
        last=stamp;
        if(pending.size()>=CAPACITY){
            // Time matters more than delivering obsolete sound after a stall.
            while(pending.size()>1)pending.removeFirst();
        }
        pending.addLast(new Packet(stamp,samples));
        return true;
    }
    long read(short[] target){
        Packet packet;
        synchronized(this){
            if(!running&&pending.size()>=2)running=true;
            packet=running?pending.pollFirst():null;
            if(packet==null)running=false;
        }
        if(packet==null){Arrays.fill(target,(short)0);return -1;}
        int peak=0;
        for(int i=0,j=0;i<SAMPLES;i++,j+=2){
            target[i]=(short)((packet.pcm[j]&255)|(packet.pcm[j+1]<<8));
            peak=Math.max(peak,Math.abs((int)target[i]));
        }
        if(peak>1)signal++;
        return packet.time;
    }
    long audibleBlocks(){return signal;}
    void sent(long stamp){
        if(stamp>=0&&read++%2==0)submitted.accept(stamp);
    }
    synchronized void reset(){pending.clear();running=false;last=-1;}
    synchronized void close(){closed=true;reset();}
}

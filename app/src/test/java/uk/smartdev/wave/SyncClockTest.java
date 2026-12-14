package uk.smartdev.wave;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Arrays;
import java.util.Random;

public class SyncClockTest {
    @Test public void longDelayUsesFirstMovingAudioAndResetsOnEveryJump(){
        assertEquals(5400,SyncClock.estimate(new int[]{5580,5620,5560}));
        SyncClock c=new SyncClock();
        c.reset(31000);
        for(int i=0;i<1100;i++)c.push(i*26L,31000,false);
        assertEquals(0,c.startsAt(29000,5400));
        for(int i=0;i<40;i++)c.push(30000+i*26L,31000+i*26L,true);
        assertEquals(35400,c.startsAt(31020,5400));
        assertEquals(37000,c.startsAt(31020,7000));
        assertEquals(0,c.startsAt(31020,0));
        assertFalse(c.at(36999,7000).moving);
        assertTrue(c.at(37000,7000).moving);
        assertEquals(31005,c.at(37005,7000).ms);
        c.reset(62300);
        c.push(40000,62300,true);
        c.reset(90000);
        c.push(41000,90000,false);
        assertEquals(0,c.startsAt(41200,7000));
        assertEquals(90000,c.at(41200,7000).ms);
        c.push(43000,90000,true);
        assertEquals(50000,c.startsAt(43500,7000));
        assertEquals(0,c.startsAt(50000,7000));
    }
    @Test public void wrappedHistoryTracksAFullLocalDelayAndSeveralShortResumes(){
        SyncClock c=new SyncClock();
        for(int i=0;i<2000;i++)c.push(i*26L,i*26L,true);
        long now=1999*26L;
        assertEquals(now-8000,c.at(now,8000).ms);
        c.reset(600);
        c.push(now,600,true);
        c.push(now+100,700,false);
        c.push(now+300,700,true);
        assertEquals(now+5400,c.startsAt(now+350,5400));
        assertTrue(c.at(now+5400,5400).moving);
        assertFalse(c.at(now+5500,5400).moving);
        assertEquals(now+5700,c.startsAt(now+5500,5400));
        assertTrue(c.at(now+5700,5400).moving);
    }
    @Test public void seekShowsTargetAtOnceAndRejectsOldDecoderWork(){
        SyncClock c=new SyncClock();
        long prior=c.version();
        assertTrue(c.submit(prior,3000,8500,true));
        c.reset(62000);
        long first=c.version();
        assertFalse(c.submit(prior,3030,8530,true));
        assertEquals(62000,c.at(3400,1800).ms);
        assertFalse(c.at(3400,1800).moving);
        c.reset(1250);
        assertFalse(c.submit(first,3401,62000,true));
        assertTrue(c.submit(c.version(),3420,1250,true));
        assertEquals(1250,c.at(5219,1800).ms);
        assertFalse(c.at(5219,1800).moving);
        assertTrue(c.at(5220,1800).moving);
        assertEquals(1269,c.at(5239,1800).ms);
    }
    @Test public void textureTimingRejectsStaleSamplesAndTracksDisplayChanges(){
        SyncClock.Display d=new SyncClock.Display();
        assertEquals(24,d.lead());
        for(int i=0;i<50;i++){
            d.submit(i*40000L,1000+i*40);
            d.shown(i*40000L,1040+i*40);
        }
        assertEquals(40,d.lead());
        d.submit(3000000,5000);d.shown(3000000,9000);
        d.shown(123456,9200);
        assertEquals(40,d.lead());
        for(int i=0;i<50;i++){
            d.submit(i*40000L,10000+i*40);
            d.shown(i*40000L,10012+i*40);
        }
        assertEquals(12,d.lead());
    }
    @Test public void pictureFollowsWhatHasLeftTheSpeaker(){
        SyncClock c=new SyncClock();
        for(int i=0;i<180;i++)c.push(i*26,i*26,true);
        for(int i=180;i<195;i++)c.push(i*26,4680,false);
        for(int i=195;i<210;i++)c.push(i*26,60000+(i-195)*26,true);
        assertFalse(c.at(10,1200).moving);
        assertTrue(c.at(5690,1200).moving);
        assertEquals(4490,c.at(5690,1200).ms);
        assertFalse(c.at(6000,1200).moving);
        assertEquals(4680,c.at(6000,1200).ms);
        assertEquals(60030,c.at(6300,1200).ms);
        assertEquals(60130,c.at(6300,1100).ms);
        assertFalse(c.at(9000,1200).moving);
        for(int i=210;i<80000;i++)c.push(i*26,i*26,true);
        assertEquals(80000*26-8000,c.at(80000*26,8000).ms);
    }
    @Test public void measureMedianAndRejectNoise(){
        assertEquals(2120,SyncClock.estimate(new int[]{2310,2300,2290}));
        assertEquals(2130,SyncClock.estimate(new int[]{2310,2300,6800}));
        assertEquals(-1,SyncClock.estimate(new int[]{2310,2800,4500}));
        assertEquals(-1,SyncClock.estimate(new int[]{12,400,405}));
        SyncClock.Cue c=new SyncClock.Cue();
        short[] pcm=new short[2304];Arrays.fill(pcm,(short)5);
        c.mix(pcm,10);assertEquals(5,pcm[33]);assertEquals(-1,c.start());
        c.arm();c.mix(pcm,62);assertEquals(62,c.start());
        int peak=0;
        for(int i=0;i<pcm.length;i+=2){assertEquals(pcm[i],pcm[i+1]);peak=Math.max(peak,Math.abs(pcm[i]));}
        assertTrue(peak>=4300&&peak<=4400);
        c.cancel();c.mix(pcm,200);assertEquals(-1,c.start());
    }
    @Test public void convertWithoutDrift(){
        for(int hz:new int[]{8000,16000,22050,32000,44100,48000,96000}){
            for(int channels:new int[]{1,2}){
                short[] samples=new short[hz*3*channels];
                for(int n=0;n<samples.length/channels;n++){
                    samples[n*channels]=(short)(20000*Math.sin(n*440*2*Math.PI/hz));
                    if(channels==2)samples[n*channels+1]=(short)-samples[n*channels];
                }
                SyncClock.Converter converter=new SyncClock.Converter(hz,channels);
                short[] expected=new SyncClock.Converter(hz,channels).convert(samples);
                assertEquals(44100*3*2,expected.length);
                int count=0,crossings=0;
                Random r=new Random(99);
                for(int n=0;n<samples.length;){
                    int end=Math.min(samples.length,n+(1+r.nextInt(900))*channels);
                    short[] result=converter.convert(Arrays.copyOfRange(samples,n,end));
                    for(short s:result)assertEquals(expected[count++],s);
                    n=end;
                }
                assertEquals(expected.length,count);
                for(int i=0;i<count;i+=2){
                    assertEquals(expected[i]*(channels==2?-1:1),expected[i+1]);
                    if(i>0&&expected[i]>0&&expected[i-2]<=0)crossings++;
                }
                assertEquals(1320,crossings,1);
            }
        }
    }
    @Test public void preserveManualVolume(){
        assertTrue(Listening.restorable(24,8));
        assertFalse(Listening.restorable(24,9));
        assertFalse(Listening.restorable(1,0));
    }
}

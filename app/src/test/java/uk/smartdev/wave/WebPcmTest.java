package uk.smartdev.wave;

import java.util.Base64;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.*;

public class WebPcmTest {
    private final AtomicLong tick=new AtomicLong(-1);
    private final WebPcm track=new WebPcm(tick::set);
    private final short[] pcm=new short[WebPcm.SAMPLES];
    private String block(int stamp,int level){
        byte[] b=new byte[WebPcm.BYTES];
        b[0]=(byte)level;b[1]=(byte)(level>>8);b[2]=0;b[3]=(byte)128;
        return "A"+stamp+":"+Base64.getEncoder().encodeToString(b);
    }
    @Test public void stereoBlocksArePrimedOnceAndUnderflowIsSilence(){
        assertTrue(track.offer(block(7,23000)));
        assertEquals(-1,track.read(pcm));
        assertTrue(track.offer(block(8,-3200)));
        long first=track.read(pcm);assertEquals(7,first);
        assertEquals(23000,pcm[0]);assertEquals(Short.MIN_VALUE,pcm[1]);
        track.sent(first);assertEquals(7,tick.get());
        assertEquals(8,track.read(pcm));assertEquals(-3200,pcm[0]);
        assertEquals(-1,track.read(pcm));assertArrayEquals(new short[pcm.length],pcm);
        assertEquals(2,track.audibleBlocks());
    }
    @Test public void aStallDropsObsoleteSoundAndSeekingClearsTheQueue(){
        for(int i=1;i<=WebPcm.CAPACITY+1;i++)assertTrue(track.offer(block(i,i)));
        assertEquals(WebPcm.CAPACITY,track.read(pcm));
        track.reset();assertEquals(-1,track.read(pcm));
        assertTrue(track.offer(block(1,120)));
        track.close();assertFalse(track.offer(block(2,700)));
        assertEquals(-1,track.read(pcm));assertEquals(0,pcm[0]);
    }
    @Test public void rejectsBadPacketsAndDuplicateOrLateSamples(){
        String valid=block(100,40);
        for(String bad:new String[]{null,"",valid.substring(2),valid+"A",valid.substring(0,50),
                valid.replace("A100:","A-11:"),valid.replace("A100:","A1x:"),valid.replace(":",":?").substring(1),
                valid.substring(0,valid.length()-1)+"!"})assertFalse(track.offer(bad));
        assertTrue(track.offer(valid));assertFalse(track.offer(valid));assertFalse(track.offer(block(99,40)));
        assertEquals(-1,track.read(pcm));
    }
}

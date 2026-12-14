package uk.smartdev.wave;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;
import static org.junit.Assert.*;

public class AvcSeekTest {
    @Test public void skipOnlyASingleDisposableSlice(){
        ByteBuffer in=ByteBuffer.allocateDirect(16).order(ByteOrder.LITTLE_ENDIAN);
        in.put(new byte[]{0,0,0,1,1,12,8,0,0,3,1}).flip();
        assertTrue(AvcSeek.disposable(in,in.limit()));
        assertEquals(0,in.position());
        for(int h=0;h<256;h++){
            in.put(4,(byte)h);
            assertEquals(h==1,AvcSeek.disposable(in,in.limit()));
        }
        in.put(4,(byte)1);
        for(int n=0;n<7;n++)assertFalse(AvcSeek.disposable(in,n));
        assertFalse(AvcSeek.disposable(in,12));
        assertFalse(AvcSeek.disposable(ByteBuffer.allocate(65537),65537));
    }

    @Test public void retainOtherFramingAndAdditionalUnits(){
        byte[] sample={0,0,0,1,1,12,8,0,0,1,0x41,12};
        ByteBuffer in=ByteBuffer.wrap(sample);
        assertFalse(AvcSeek.disposable(in,in.limit()));
        sample[9]=0;
        sample[10]=1;
        assertFalse(AvcSeek.disposable(in,in.limit()));
        sample[3]=8;
        assertFalse(AvcSeek.disposable(in,7));
        sample[2]=1;
        assertFalse(AvcSeek.disposable(in,7));
    }
}

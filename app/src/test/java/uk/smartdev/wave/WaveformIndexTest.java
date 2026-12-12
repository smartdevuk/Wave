package uk.smartdev.wave;

import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class WaveformIndexTest {
    private static final String URI="x-file-cifs://NAS/share/Caf%C3%A9/Mix/Song%20+%201.wav";

    // Golden record from tests/test_waveforms.py, including the two-channel anti-phase signal.
    private static byte[] record(){
        byte[] bytes=new byte[292];
        String sha="c025bf61470a4868219f688211086335c0e909d6c64c30b3390155ea864e65e0";
        for(int i=0;i<32;i++)bytes[i]=(byte)Integer.parseInt(sha.substring(2*i,2*i+2),16);
        ByteBuffer.wrap(bytes).putInt(32,4000);
        Arrays.fill(bytes,100,164,(byte)161);
        Arrays.fill(bytes,164,228,(byte)255);
        return bytes;
    }
    private static byte[] pack(byte[]... records)throws Exception{
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        ByteBuffer file=ByteBuffer.allocate(44+292*records.length);
        file.putLong(0x57415645414d5031L).putInt(records.length).position(44);
        for(byte[] bytes:records){file.put(bytes);sha.update(bytes);}
        file.position(12);file.put(sha.digest());
        return file.array();
    }
    private static int install(Context app,byte[] data)throws Exception{
        File file=new File(app.getCacheDir(),"input.waveforms");
        Files.write(file.toPath(),data);
        return WaveformIndex.install(app,Uri.fromFile(file));
    }

    @Test public void importLookupAndRejectBrokenReplacement()throws Exception{
        Context app=RuntimeEnvironment.getApplication();
        byte[] song=record(),first=record(),last=record();
        first[0]=1;last[0]=(byte)255;
        assertEquals(3,install(app,pack(first,song,last)));
        assertEquals(3,WaveformIndex.count(app));
        float[] levels=WaveformIndex.find(app,URI,4);
        assertEquals(256,levels.length);
        for(int i=0;i<256;i++)assertEquals(i<64 || i>=192?0:i<128?161/255f:1,levels[i],0f);
        assertArrayEquals(levels,WaveformIndex.find(app,
                "x-file-cifs://backup/music/Cafe%CC%81/MIX/Song %2B 1.wav",5),0f);
        assertNull(WaveformIndex.find(app,URI.replace("Mix/","Other/"),4));
        assertNull(WaveformIndex.find(app,URI,7));
        assertNull(WaveformIndex.find(app,"https://host/file",4));
        byte[] damaged=pack(song),huge=pack(song);
        damaged[101]++;
        ByteBuffer.wrap(huge).putInt(8,Integer.MAX_VALUE);
        byte[] invalid=record();ByteBuffer.wrap(invalid).putInt(32,-1);
        for(byte[] bad:new byte[][]{pack(),pack(song,first),pack(song,song),pack(invalid),huge,damaged,
                Arrays.copyOf(pack(song),337),Arrays.copyOf(pack(song),335)}){
            try{install(app,bad);fail("Broken file accepted");}catch(IOException expected){}
            assertEquals(3,WaveformIndex.count(app));
            assertArrayEquals(levels,WaveformIndex.find(app,URI,4),0f);
        }
        assertEquals(1,install(app,pack(first)));
        assertNull(WaveformIndex.find(app,URI,4));
        WaveformIndex.clear(app);
        assertEquals(0,WaveformIndex.count(app));
    }
}

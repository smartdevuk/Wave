package uk.smartdev.wave;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaFormat;
import android.net.Uri;
import java.io.File;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowMediaCodec;
import org.robolectric.shadows.ShadowMediaExtractor;
import org.robolectric.shadows.util.DataSource;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class AudioPeaksTest {
    @Test public void stereoTimeMappingIndependentOfAudioBufferBoundaries(){
        int rate=44100;
        int[] amplitudes={0,2000,8000,32000};
        AudioPeaks peaks=new AudioPeaks(4000000);
        ByteBuffer chunk=ByteBuffer.allocateDirect(1152*4+8).order(ByteOrder.nativeOrder());
        for(int offset=0;offset<4*rate;offset+=1152){
            chunk.clear();
            chunk.position(8); // Ignore any preceding codec bytes.
            for(int frame=offset;frame<Math.min(offset+1152,4*rate);frame++){
                int v=amplitudes[frame/rate]*(frame%2==0?1:-1);
                chunk.putShort((short)v).putShort((short)-v);
            }
            chunk.flip();
            chunk.position(8);
            assertTrue(peaks.add(chunk,Math.round(offset*1e6/rate),rate,2,AudioFormat.ENCODING_PCM_16BIT));
        }
        float[] wave=peaks.finish();
        assertEquals(256,wave.length);
        float[] expected={0,.25f,.5f,1};
        for(int i=0;i<wave.length;i++)assertEquals(expected[i/64],wave[i],.0001f);
    }

    @Test public void floatMonoShowsQuietPassagesDespiteOutlier(){
        int rate=32768;
        ByteBuffer pcm=ByteBuffer.allocate(rate*4).order(ByteOrder.nativeOrder());
        for(int i=0;i<rate;i++)pcm.putFloat(i<128?1f:i<rate/2?.025f:.1f);
        pcm.flip();
        AudioPeaks peaks=new AudioPeaks(1000000);
        assertTrue(peaks.add(pcm,0,rate,1,AudioFormat.ENCODING_PCM_FLOAT));
        float[] wave=peaks.finish();
        assertEquals(1,wave[0],0);
        assertEquals(.5f,wave[127],.0001f);
        assertEquals(1,wave[128],0);
        assertEquals(1,wave[255],0);
    }

    @Test public void silenceTruncationAndWrongDuration(){
        AudioPeaks blank=new AudioPeaks(1000000);
        assertTrue(blank.add(ByteBuffer.allocate(16000),0,8000,1,AudioFormat.ENCODING_PCM_16BIT));
        assertArrayEquals(new float[256],blank.finish(),0);
        AudioPeaks truncated=new AudioPeaks(12000000);
        assertTrue(truncated.add(ByteBuffer.allocate(16000),0,8000,1,AudioFormat.ENCODING_PCM_16BIT));
        assertNull(truncated.finish());
        assertFalse(truncated.add(ByteBuffer.allocate(3),0,8000,1,AudioFormat.ENCODING_PCM_16BIT));
        assertTrue(AudioPeaks.sameLength(185000000L,185816000L));
        assertFalse(AudioPeaks.sameLength(185000000L,207000000L));
    }

    @Test public void localOnlyAndCallerKeepsDescriptor()throws Exception {
        Context app=RuntimeEnvironment.getApplication();
        assertNull(AudioPeaks.read(app,Uri.parse("https://example.org/audio"),20,()->true));
        assertNull(AudioPeaks.read(app,Uri.parse("x-file-cifs://nas/music/a.mp3"),20,()->true));
        assertNull(AudioPeaks.read(app,Uri.parse("content://example/track"),20,()->false));
        File file=File.createTempFile("peaks",".tmp",app.getCacheDir());
        try(FileInputStream in=new FileInputStream(file)){
            assertNull(AudioPeaks.read(in.getFD(),20,()->false));
            assertNull(AudioPeaks.read(in.getFD(),20,()->true));
            assertTrue(in.getFD().valid());
        }finally{file.delete();}
    }

    @Test public void relayDescriptorThroughExtractorAndPassThroughCodec()throws Exception {
        File file=File.createTempFile("peaks",".tmp",RuntimeEnvironment.getApplication().getCacheDir());
        try(FileInputStream in=new FileInputStream(file)){
            MediaFormat format=MediaFormat.createAudioFormat("audio/raw",8000,1);
            format.setLong(MediaFormat.KEY_DURATION,1000000);
            ByteBuffer pcm=ByteBuffer.allocate(16000).order(ByteOrder.nativeOrder());
            for(int i=0;i<8000;i++)pcm.putShort((short)(i<4000?0:32767));
            ShadowMediaExtractor.addTrack(DataSource.toDataSource(in.getFD()),format,pcm.array());
            ShadowMediaCodec.addDecoder("audio/raw",new ShadowMediaCodec.CodecConfig(16384,16384,
                    (source,output)->output.put(source)));
            assertNull(AudioPeaks.read(in.getFD(),60,()->true));
            float[] wave=AudioPeaks.read(in.getFD(),1,()->true);
            assertEquals(0,wave[127],0);
            assertEquals(1,wave[128],0);
            assertTrue(in.getFD().valid());
        }finally{file.delete();}
    }
}

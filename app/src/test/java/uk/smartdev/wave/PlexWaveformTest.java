package uk.smartdev.wave;

import android.content.Context;
import android.net.Uri;
import android.os.Looper;
import java.io.File;
import java.io.InterruptedIOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,shadows={PlexWaveformTest.Relay.class,PlexWaveformTest.Decoder.class},
        instrumentedPackages="uk.smartdev.wave")
public class PlexWaveformTest {
    private static final String URL="http://192.168.1.3:32000/";
    private static final CountDownLatch first=new CountDownLatch(1),second=new CountDownLatch(1),
            cancelled=new CountDownLatch(1),finish=new CountDownLatch(1);
    private static volatile String decoded;

    @Implements(value=PlexMusicService.class,isInAndroidSdk=false)
    public static class Relay {
        @Implementation protected static MusicCatalog.Entry original(String url){
            String id=url.substring(URL.length());
            return new MusicCatalog.Entry(id,"Song","Artist","Album","",
                    "wave-plex:0123456789abcdef0123456789abcdef/"+id,"track",false,180,1);
        }
        @Implementation protected static File cached(String url){return null;}
        @Implementation protected static File awaitCached(String url,long timeout)throws InterruptedIOException{
            (url.endsWith("1.mp3")?first:second).countDown();
            try{
                if(!finish.await(10,TimeUnit.SECONDS))throw new InterruptedIOException();
                return new File("/cache",url.substring(URL.length()));
            }catch(InterruptedException interrupted){
                cancelled.countDown();
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
        }
    }
    @Implements(value=AudioPeaks.class,isInAndroidSdk=false)
    public static class Decoder {
        @Implementation protected static float[] read(Context c,Uri uri,int seconds,BooleanSupplier wanted){
            decoded=uri.getLastPathSegment();
            return new float[]{0.2f,1,0.3f};
        }
    }
    @Test public void skipDuringDownloadOnlyMeasuresTheNewTrack()throws Exception{
        Context app=RuntimeEnvironment.getApplication();
        WaveformBar bar=new WaveformBar(app);
        PlayerWaveform waveform=new PlayerWaveform(app,bar);
        Sonos.Now now=new Sonos.Now();
        now.duration=180;
        try{
            now.trackUri=URL+"1.mp3";
            waveform.bind(now,null);
            assertTrue(first.await(5,TimeUnit.SECONDS));
            now.trackUri=URL+"2.mp3";
            waveform.bind(now,null);
            assertTrue(cancelled.await(5,TimeUnit.SECONDS));
            assertTrue(second.await(5,TimeUnit.SECONDS));
            assertNull(decoded);
            assertFalse(bar.measured());
            finish.countDown();
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(!bar.measured() && System.nanoTime()<deadline){
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                Thread.sleep(10);
            }
            assertEquals("2.mp3",decoded);
            assertTrue(bar.measured());
        }finally{finish.countDown();waveform.cancel();PlayerWaveform.clearCache();}
    }
}

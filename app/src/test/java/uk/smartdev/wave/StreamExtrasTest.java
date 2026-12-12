package uk.smartdev.wave;

import android.app.Application;
import android.content.Intent;
import android.os.Looper;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@LooperMode(LooperMode.Mode.PAUSED)
public class StreamExtrasTest {
    @Test public void perSessionStop() {
        Application app=RuntimeEnvironment.getApplication();
        Sonos.Room room=new Sonos.Room("RINCON_R","Main","192.168.1.20","RINCON_R");
        StreamService.Session first=new StreamService.Session(room,"192.168.1.4");
        StreamService.Session second=new StreamService.Session(room,"192.168.1.4");
        try {
            StreamService.active=first;
            Sleep.schedule(app,first,1);
            Sleep.schedule(app,first,0);
            shadowOf(Looper.getMainLooper()).idleFor(1500,TimeUnit.MILLISECONDS);
            assertNull(shadowOf(app).getNextStoppedService());
            Sleep.schedule(app,first,1);
            Sleep.ended(first);
            StreamService.active=second;
            shadowOf(Looper.getMainLooper()).idleFor(1500,TimeUnit.MILLISECONDS);
            assertNull(shadowOf(app).getNextStoppedService());
            Sleep.schedule(app,second,1);
            shadowOf(Looper.getMainLooper()).idleFor(1250,TimeUnit.MILLISECONDS);
            Intent stop=shadowOf(app).getNextStoppedService();
            assertNotNull(stop);
            assertEquals(StreamService.class.getName(),stop.getComponent().getClassName());
            assertFalse(WaveTile.consume(new Intent(WaveTile.REQUEST)));
        } finally {
            StreamService.active=null;
            Sleep.ended(first);Sleep.ended(second);
            first.transport.shutdownNow();second.transport.shutdownNow();
        }
    }
    @Test public void frequencyBands(){
        Spectrum silent=new Spectrum();
        silent.measure(new short[2304]);
        for(float value:silent.levels)assertEquals(0,value,0);
        int last=-1;
        for(int hz:new int[]{95,440,1000,8000,14500}) {
            Spectrum s=new Spectrum();
            short[] pcm=new short[2304];
            for(int i=0;i<pcm.length;i+=2) {
                pcm[i]=(short)(21000*Math.sin(Math.PI*i*hz/44100.0));
                pcm[i+1]=(short)-pcm[i];
            }
            s.measure(pcm);
            int peak=0;
            for(int i=1;i<s.levels.length;i++)if(s.levels[i]>s.levels[peak])peak=i;
            assertTrue("Distinct peak at "+hz,peak>last);
            assertTrue(s.levels[peak]>.8f);
            last=peak;
        }
    }
}

package uk.smartdev.wave;

import android.content.Context;
import android.media.AudioManager;
import android.os.Looper;
import android.os.SystemClock;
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
public class StreamControlsTest {
    private static final int MUSIC=AudioManager.STREAM_MUSIC;
    private void waitMs(long ms) {
        shadowOf(Looper.getMainLooper()).idleFor(ms,TimeUnit.MILLISECONDS);
    }

    @Test public void muteOnlyDuringSuccessfulCapture() {
        Context c=RuntimeEnvironment.getApplication();
        AudioManager audio=c.getSystemService(AudioManager.class);
        Sonos.Room room=new Sonos.Room("RINCON_TEST","Study","192.168.1.4","RINCON_TEST");
        StreamService.Session s=new StreamService.Session(room,"192.168.1.6");
        StreamControls controls=new StreamControls(c,s);
        House.get(c).prefs.edit().clear().apply();
        audio.setStreamVolume(MUSIC,6,0);
        assertFalse(StreamControls.autoMute(c));
        assertFalse(StreamControls.volumeKey(c,1));
        try {
            StreamService.active=s;
            controls.start();
            StreamControls.autoMute(c,true);
            waitMs(600);
            assertFalse(audio.isStreamMute(MUSIC));
            s.status="Live";
            waitMs(600);
            assertFalse(audio.isStreamMute(MUSIC)); // silent input
            s.signal=SystemClock.elapsedRealtime();
            waitMs(300);
            assertTrue(audio.isStreamMute(MUSIC));
            StreamControls.recover(c);
            assertTrue(audio.isStreamMute(MUSIC)); // rotating activity
            waitMs(3000);
            assertFalse(audio.isStreamMute(MUSIC)); // no samples survived mute
            s.signal=SystemClock.elapsedRealtime();
            waitMs(300);
            assertFalse(audio.isStreamMute(MUSIC)); // no repeated muting
            StreamControls.autoMute(c,false);
            for (int n=0;n<15;n++) {
                s.signal=SystemClock.elapsedRealtime();
                if (n==0) StreamControls.autoMute(c,true);
                waitMs(300);
                assertTrue(audio.isStreamMute(MUSIC));
            }
            StreamControls.autoMute(c,false);
            assertFalse(audio.isStreamMute(MUSIC));
            assertEquals(6,audio.getStreamVolume(MUSIC));
            audio.adjustStreamVolume(MUSIC,AudioManager.ADJUST_MUTE,0);
            StreamControls.autoMute(c,true);
            StreamControls.autoMute(c,false);
            assertTrue(audio.isStreamMute(MUSIC)); // pre-existing mute
            audio.adjustStreamVolume(MUSIC,AudioManager.ADJUST_UNMUTE,0);
            s.signal=SystemClock.elapsedRealtime();
            StreamControls.autoMute(c,true);
            assertTrue(audio.isStreamMute(MUSIC));
            audio.adjustStreamVolume(MUSIC,AudioManager.ADJUST_UNMUTE,0);
            audio.setStreamVolume(MUSIC,3,0);
            waitMs(1200);
            assertFalse(audio.isStreamMute(MUSIC)); // user override
            controls.close();
            assertEquals(3,audio.getStreamVolume(MUSIC));
            StreamControls next=new StreamControls(c,s);
            s.signal=SystemClock.elapsedRealtime();
            next.start();
            assertTrue(audio.isStreamMute(MUSIC));
            next.close();
            assertFalse(audio.isStreamMute(MUSIC)); // normal stream stop
            assertEquals(3,audio.getStreamVolume(MUSIC));
            StreamService.active=null;
            audio.adjustStreamVolume(MUSIC,AudioManager.ADJUST_MUTE,0);
            House.get(c).prefs.edit().putLong("wave_muted_at",System.currentTimeMillis()).apply();
            StreamControls.recover(c);
            assertFalse(audio.isStreamMute(MUSIC)); // process death
        } finally {
            controls.close();
            s.transport.shutdownNow();
            StreamService.active=null;
        }
    }
}

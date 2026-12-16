package uk.smartdev.wave;

import android.app.Application;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowMediaPlayer;
import org.robolectric.shadows.util.DataSource;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static uk.smartdev.wave.ScreenTest.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w342dp-h740dp-xxhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class PodcastEpisodeScreenTest {
    @Test public void playFromEpisodesOpensControlsBeforeAudioAndBackReturnsToTheShow() throws Exception {
        Application app=RuntimeEnvironment.getApplication();
        PodcastStore.Show show=new PodcastStore.Show();
        show.title="Travel";show.feed="https://192.0.2.10/feed.xml";
        PodcastStore.Episode e=new PodcastStore.Episode();
        e.title="The road home";e.show=show.title;e.feed=show.feed;
        e.url="https://192.0.2.10/road.mp3";e.duration=1800;
        show.episodes.add(e);
        PodcastStore db=PodcastStore.get(app);
        db.enqueue(e);
        // The file is longer than the publisher's estimate.
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(e.url),new ShadowMediaPlayer.MediaInfo(2000000,20));
        PodPlayer p=PodPlayer.get(app);
        ExecutorService work=(ExecutorService)get(p,"worker");
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a=c.get();
            call(a,"chooseTab",2);
            PodcastScreen screen=(PodcastScreen)get(a,"podcasts");
            View root=(View)get(screen,"root");
            call(screen,"openShow",show);
            assertNull(action(root,"Jump to"));
            assertNull(action(root,"Start at"));
            assertTrue(action(root,"Play episode "+e.title).performClick());
            assertNull(action(root,"Jump to"));
            assertNull(action(root,"Start at"));
            assertNotNull(action(root,"Episode position"));
            assertNotNull(action(root,"Cancel episode"));
            assertNull(shadowOf(a).getLastRequestedPermission());
            assertFalse(a.house.prefs.getBoolean("notified",false));
            assertNull(action(root,"Refresh episodes"));
            assertFalse(p.confirmed());
            assertEquals(1,db.queue().size());
            // Let playback complete its startup with the Activity behind another window.
            c.pause().stop();
            Intent intent=shadowOf(app).getNextStartedService();
            ServiceController<PodService> ctrl=Robolectric.buildService(PodService.class).create();
            try {
                ctrl.get().onStartCommand(intent,0,1);
                work.submit(()->{}).get(5,TimeUnit.SECONDS);
                shadowOf(Looper.getMainLooper()).idleFor(1200,TimeUnit.MILLISECONDS);
                assertTrue(p.error,p.confirmed());
                c.restart().start().resume();
                shadowOf(Looper.getMainLooper()).idle();
                assertNotNull(action(root,"Episode position"));
                assertNotNull(action(root,"Pause podcast"));
                assertEquals(2000,p.duration);
                assertTrue(db.queue().isEmpty());
                a.onBackPressed();
                assertNotNull(action(root,"Refresh episodes"));
                assertNotNull(action(root,"Play "+e.title));
                assertTrue(p.playing);
                shadowOf(Looper.getMainLooper()).idleFor(1500,TimeUnit.MILLISECONDS);
                int session=p.requestId();
                assertTrue(action(root,"Play "+e.title).performClick());
                assertEquals(session,p.requestId());
                assertNotNull(action(root,"Episode position"));
                assertTrue(action(root,"Back").performClick());
                assertNotNull(action(root,"Refresh episodes"));
                // Resuming a paused episode at a measured time beyond the feed length
                // must not clamp to the shorter estimate when the service restarts.
                p.pause();
                call(screen,"listen",e,1920);
                assertNotNull(action(root,"Episode position"));
                assertEquals(1920,p.position);
                a.onBackPressed();
                work.submit(()->{}).get(5,TimeUnit.SECONDS);
                shadowOf(Looper.getMainLooper()).idleFor(1400,TimeUnit.MILLISECONDS);
                assertTrue(p.confirmed());
                assertEquals(1920,p.position,2);
                assertNotNull(action(root,"Refresh episodes"));
                assertNull(action(root,"Jump to"));
            } finally { ctrl.destroy(); }
        }
    }
}

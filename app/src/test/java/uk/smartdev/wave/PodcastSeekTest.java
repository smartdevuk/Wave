package uk.smartdev.wave;

import android.app.Application;
import android.content.Intent;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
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
public class PodcastSeekTest {
    private static final String URL="https://192.0.2.10/podcast.mp3";
    private static final List<Integer> seeks=new CopyOnWriteArrayList<>();
    private static volatile String source=URL;
    @Implements(value=Sonos.class,isInAndroidSdk=false)
    public static class Speaker {
        @Implementation protected static String currentUri(String ip) { return source; }
        @Implementation protected static void seek(String ip,int seconds) { seeks.add(seconds); }
    }
    private static PodcastStore.Episode episode() {
        PodcastStore.Episode e=new PodcastStore.Episode();
        e.title="Car journey";e.show="Long episodes";e.url=URL;e.duration=5411;
        e.feed="https://192.0.2.10/feed";
        return e;
    }
    private static void flush(PodPlayer p) throws Exception {
        ((ExecutorService)get(p,"worker")).submit(()->{}).get(5,TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idle();
    }
    private static void click(View view,String name) {
        View v=action(view,name);
        assertNotNull(name,v);
        assertTrue(name,v.isEnabled() && v.performClick());
        shadowOf(Looper.getMainLooper()).idle();
    }
    private static void touch(View v,int action,float fraction) {
        long t=SystemClock.uptimeMillis();
        float x=v.getPaddingLeft()+(v.getWidth()-v.getPaddingLeft()-v.getPaddingRight())*fraction;
        MotionEvent event=MotionEvent.obtain(t,t,action,x,v.getHeight()/2f,0);
        try { assertTrue(v.dispatchTouchEvent(event)); }
        finally { event.recycle(); }
    }
    private static WaveformBar slider(MainActivity a,View root) {
        WaveformBar bar=(WaveformBar)action(root,"Episode position");
        assertNotNull(bar);
        assertTrue(bar.isEnabled());
        bar.measure(spec(a.dp(300)),spec(a.dp(48)));
        bar.layout(0,0,a.dp(300),a.dp(48));
        return bar;
    }
    @Test public void tapDuringLoadingStartsAtTheSelectedPositionWithoutAPrompt() throws Exception {
        Application app=RuntimeEnvironment.getApplication();
        PodcastStore.Episode e=episode();
        PodPlayer p=PodPlayer.get(app);
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(e.url),new ShadowMediaPlayer.MediaInfo(e.duration*1000,20));
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a=c.get();
            call(a,"chooseTab",2);
            PodcastScreen screen=(PodcastScreen)get(a,"podcasts");
            View root=(View)get(screen,"root");
            PodcastStore.Show show=new PodcastStore.Show();
            show.title=e.show;show.feed=e.feed;show.episodes.add(e);
            call(screen,"openShow",show);
            click(root,"Play episode "+e.title);
            assertTrue(p.busy);
            WaveformBar bar=slider(a,root);
            touch(bar,MotionEvent.ACTION_DOWN,.5f);
            touch(bar,MotionEvent.ACTION_UP,.5f);
            assertEquals(2705,p.position,2);
            assertNull(shadowOf(a).getLastRequestedPermission());
            Intent intent=shadowOf(app).getNextStartedService();
            ServiceController<PodService> ctrl=Robolectric.buildService(PodService.class).create();
            try {
                ctrl.get().onStartCommand(intent,0,1);
                flush(p);
                shadowOf(Looper.getMainLooper()).idleFor(1200,TimeUnit.MILLISECONDS);
                assertTrue(p.error,p.playing);
                assertEquals(2705,p.position,2);
                assertEquals(2705,slider(a,root).getProgress(),2);
            } finally { ctrl.destroy(); }
        }
    }
    @Test public void scrubWhileStartingThenTapWhilePaused() throws Exception {
        Application app=RuntimeEnvironment.getApplication();
        PodcastStore.Episode e=episode();
        PodcastStore db=PodcastStore.get(app);
        db.progress(e,92);
        db.enqueue(e);
        PodPlayer p=PodPlayer.get(app);
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(e.url),new ShadowMediaPlayer.MediaInfo(e.duration*1000,20));
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a=c.get();
            View root=a.getWindow().getDecorView();
            click(root,"Podcasts");
            PodcastScreen screen=(PodcastScreen)get(a,"podcasts");
            root=(View)get(screen,"root");
            PodcastStore.Show show=new PodcastStore.Show();
            show.title=e.show;show.feed=e.feed;show.episodes.add(e);
            call(screen,"openShow",show);
            click(root,"Play "+e.title);
            assertNull(action(root,"Start at"));
            assertNull(action(root,"Jump to"));
            assertEquals(92,p.position);
            WaveformBar bar=slider(a,root);
            assertEquals(e.duration,bar.getMax());
            touch(bar,MotionEvent.ACTION_DOWN,.15f);
            touch(bar,MotionEvent.ACTION_MOVE,.50f);
            assertEquals(92,p.position);
            assertEquals(2705,bar.getProgress(),2);
            Intent intent=shadowOf(app).getNextStartedService();
            ServiceController<PodService> ctrl=Robolectric.buildService(PodService.class).create();
            try {
                ctrl.get().onStartCommand(intent,0,1);
                flush(p);
                shadowOf(Looper.getMainLooper()).idleFor(1200,TimeUnit.MILLISECONDS);
                assertTrue(p.error,p.playing);
                screen.refresh();
                assertSame(bar,action(root,"Episode position"));
                touch(bar,MotionEvent.ACTION_UP,.50f);
                assertEquals(2705,p.position,2);
                assertTrue(p.playing);
                click(root,"Pause podcast");
                int paused=p.position;
                // Scrolling down the queue can cancel a drag on the progress bar.
                bar=slider(a,root);
                touch(bar,MotionEvent.ACTION_DOWN,.20f);
                touch(bar,MotionEvent.ACTION_MOVE,.75f);
                assertTrue(bar.isPressed());
                touch(bar,MotionEvent.ACTION_CANCEL,.75f);
                assertEquals(paused,p.position);
                assertEquals(paused,bar.getProgress());
                touch(bar,MotionEvent.ACTION_DOWN,.25f);
                touch(bar,MotionEvent.ACTION_UP,.25f);
                assertEquals(1353,p.position,2);
                assertEquals(p.position,db.position(e));
                assertFalse(p.playing);
                click(root,"Undo last seek");
                assertEquals(paused,p.position);
                assertFalse(p.playing);
            } finally { ctrl.destroy(); }
        }
    }

    @Config(shadows=PodcastSeekTest.Speaker.class,instrumentedPackages="uk.smartdev.wave")
    @Test public void roomUsesFeedLengthAndGuardsAgainstSourceChanges() throws Exception {
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a=c.get();
            shadowOf(Looper.getMainLooper()).idleFor(350,TimeUnit.MILLISECONDS);
            call(a,"chooseTab",1);
            SonosScreen screen=(SonosScreen)get(a,"sonos");
            PodPlayer p=PodPlayer.get(a);
            p.current=episode();
            p.target=new Sonos.Room("RINCON_A","Kitchen","192.168.5.12","RINCON_A");
            p.remote=true;
            p.position=91;
            a.house.problem=a.house.busy="";
            a.house.selected=p.target.id;
            a.house.rooms=Collections.singletonList(p.target);
            set(screen,"polling",true);
            set(screen,"selected","RINCON_A|192.168.5.12");
            Sonos.Now now=new Sonos.Now();
            now.uri=URL;now.state="PAUSED_PLAYBACK";
            set(screen,"now",now);
            screen.refresh();
            View root=a.getWindow().getDecorView();
            WaveformBar bar=slider(a,root);
            assertNull(action(root,"Jump to"));
            assertEquals(5411,bar.getMax());
            assertEquals(91,bar.getProgress());
            touch(bar,MotionEvent.ACTION_DOWN,.14f);
            touch(bar,MotionEvent.ACTION_MOVE,.50f);
            assertTrue(seeks.isEmpty());
            touch(bar,MotionEvent.ACTION_UP,.50f);
            flush(p);
            assertEquals(1,seeks.size());
            assertEquals(2705,seeks.get(0),2);
            assertEquals(p.position,PodcastStore.get(a).position(p.current));
            assertFalse(p.playing);
            now.duration=p.duration=p.current.duration=0;
            screen.refresh();
            assertFalse(bar.isEnabled());
            now.duration=5411;
            screen.refresh();
            bar=slider(a,root);
            touch(bar,MotionEvent.ACTION_DOWN,.30f);
            source="https://192.0.2.10/different.mp3";
            touch(bar,MotionEvent.ACTION_UP,.30f);
            flush(p);
            assertEquals(1,seeks.size());
            assertFalse(p.error.isEmpty());
            now.uri=source;
            screen.refresh();
            assertEquals("Seek in track",bar.getContentDescription());
        }
    }
}

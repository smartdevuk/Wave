package uk.smartdev.wave;

import android.app.Application;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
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

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w342dp-h740dp-xxhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class PodcastNavigationTest {
    private ExecutorService work;
    private View decor;
    private PodcastStore.Episode episode(String name) {
        PodcastStore.Episode e=new PodcastStore.Episode();
        e.title=name;e.show="Import";e.url="https://192.0.2.10/"+name+".mp3";
        e.duration=600;
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(e.url),new ShadowMediaPlayer.MediaInfo(600000,20));
        return e;
    }
    private static View find(View root,String label) {
        if (root.getVisibility()!=View.VISIBLE) return null;
        if (label.equals(root.getContentDescription()))return root;
        if(root instanceof ViewGroup){
            ViewGroup g=(ViewGroup)root;
            for(int i=0;i<g.getChildCount();i++){
                View child=find(g.getChildAt(i),label);
                if (child!=null)return child;
            }
        }
        return null;
    }
    private void click(String label) {
        View v=find(decor,label);
        assertNotNull(label,v);assertTrue(label,v.isEnabled());assertTrue(label,v.performClick());
        shadowOf(Looper.getMainLooper()).idle();
    }
    private void drain() throws Exception {
        work.submit(()->{}).get(5,TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idleFor(1200,TimeUnit.MILLISECONDS);
    }
    @Test public void startQueueAndReturn() throws Exception {
        Application app=RuntimeEnvironment.getApplication();
        PodPlayer player=PodPlayer.get(app);
        java.lang.reflect.Field field=PodPlayer.class.getDeclaredField("worker"); field.setAccessible(true);
        work=(ExecutorService)field.get(player);
        PodcastStore db=PodcastStore.get(app);
        PodcastStore.Episode a=episode("Alpha"),b=episode("Beta"),c=episode("Gamma");
        db.enqueue(a);db.enqueue(b);db.enqueue(c);
        try(ActivityController<MainActivity> activity=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity main=activity.get();
            decor=main.getWindow().getDecorView();
            click("Podcasts");click("Up next");
            assertNull(find(decor,"Previous episode"));
            click("Play Alpha");
            // Show the controls immediately, but keep the queue intact until playback starts.
            assertNotNull(find(decor,"Episode position"));
            assertNotNull(find(decor,"Cancel episode"));
            assertEquals(3,db.queue().size());
            Intent request=shadowOf(app).getNextStartedService();
            assertEquals(PodService.class.getName(),request.getComponent().getClassName());
            ServiceController<PodService> ctrl=Robolectric.buildService(PodService.class).create();
            try {
                ctrl.get().onStartCommand(request,0,1);
                drain();
                assertTrue(player.error,player.confirmed());
                assertEquals("Alpha",player.current.title);
                assertEquals(2,db.queue().size());
                assertFalse(find(decor,"Previous episode").isEnabled());
                click("Next episode");drain();
                assertEquals("Beta",player.current.title);
                assertTrue(player.hasPreviousEpisode());
                assertEquals(1,db.queue().size());
                click("Previous episode");drain();
                assertEquals("Alpha",player.current.title);
                assertFalse(player.hasPreviousEpisode());
                assertEquals("Beta",db.queue().get(0).title);
                click("Play episode Gamma");drain();
                assertEquals("Gamma",player.current.title);
                assertEquals(1,db.queue().size());
                click("Recent");
                assertNotNull(find(decor,"Play episode Alpha"));
                click("Back");drain();
                assertNull(find(decor,"Previous episode"));
                assertNotNull(find(decor,"Open podcast player"));
                // Auto-advance and periodic updates must not open the player again.
                player.finished();drain();
                assertEquals("Beta",player.current.title);
                assertTrue(player.confirmed());assertNull(find(decor,"Previous episode"));
                click("Open podcast player");
                assertNotNull(find(decor,"Previous episode"));
                main.onBackPressed();drain();
                assertNull(find(decor,"Previous episode"));
                PodcastStore.Episode blocked=episode("Blocked");blocked.url="bad-scheme://episode";
                db.enqueue(blocked);click("Up next");click("Play Blocked");drain();
                assertFalse(player.playing);assertFalse(player.confirmed());
                assertFalse(player.error.isEmpty());
                assertNotNull(find(decor,"Play podcast"));
                main.onBackPressed();drain();
                assertNull(find(decor,"Previous episode"));
                assertEquals("Blocked",db.queue().get(0).title);
            } finally { ctrl.destroy(); }
        }
    }
}

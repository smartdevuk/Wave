package uk.smartdev.wave;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowMediaPlayer;
import org.robolectric.shadows.ShadowMediaSession;
import org.robolectric.shadows.util.DataSource;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import uk.smartdev.wave.PodcastStore.Episode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,shadows={PodcastControlsTest.Session.class,PodcastControlsTest.Speaker.class,PodcastControlsTest.Wifi.class},
        instrumentedPackages="uk.smartdev.wave")
@LooperMode(LooperMode.Mode.PAUSED)
public class PodcastControlsTest {
    private static MediaSession.Callback callback;
    private static PlaybackState state;
    private static volatile String source;
    private static volatile int volume;

    @Implements(MediaSession.class)
    public static class Session extends ShadowMediaSession {
        @Implementation protected void setCallback(MediaSession.Callback cb,Handler handler){callback=cb;}
        @Implementation protected void setPlaybackState(PlaybackState published){state=published;}
    }
    @Implements(value=Sonos.class,isInAndroidSdk=false)
    public static class Speaker {
        @Implementation protected static String currentUri(String ip){return source;}
        @Implementation protected static int adjustGroup(String ip,int delta){return volume+=delta;}
    }
    @Implements(value=House.class,isInAndroidSdk=false)
    public static class Wifi {
        @Implementation protected static String local(Context c){return "192.168.5.1";}
    }
    private static Episode item(String title){
        Episode e=new Episode();
        e.title=title;e.show="Test";e.url="https://192.0.2.10/"+title+".mp3";e.duration=600;
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(e.url),new ShadowMediaPlayer.MediaInfo(600000,20));
        return e;
    }
    private static void flush(ExecutorService work)throws Exception{
        work.submit(()->{}).get(5,TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idleFor(1200,TimeUnit.MILLISECONDS);
    }
    private static boolean action(long mask){return (state.getActions()&mask)!=0;}
    private static String custom(int index){return state.getCustomActions().get(index).getAction();}

    @Test public void phoneQueueAndStaleButton()throws Exception{
        Application app=RuntimeEnvironment.getApplication();
        PodPlayer model=PodPlayer.get(app);model.detach();
        java.lang.reflect.Field f=PodPlayer.class.getDeclaredField("worker");f.setAccessible(true);
        ExecutorService worker=(ExecutorService)f.get(model);
        Episode first=item("Alpha"),second=item("Beta");
        PodcastStore.get(app).enqueue(second);
        model.play(first,null);
        Intent start=shadowOf(app).getNextStartedService();
        ServiceController<PodService> controller=Robolectric.buildService(PodService.class).create();
        PodService service=controller.get();
        try{
            service.onStartCommand(start,0,1);flush(worker);
            assertTrue("busy="+model.busy+" error="+model.error,model.playing);
            assertTrue(action(PlaybackState.ACTION_SKIP_TO_NEXT));
            assertFalse(action(PlaybackState.ACTION_SKIP_TO_PREVIOUS));
            assertEquals(PodService.Buttons.REW,custom(0));
            Notification card=shadowOf(service.getSystemService(NotificationManager.class)).getNotification(64);
            assertEquals("Back 15 seconds",card.actions[0].title);
            assertEquals("Next episode",card.actions[2].title);
            Intent stale=shadowOf(card.actions[1].actionIntent).getSavedIntent();
            callback.onSeekTo(60000);callback.onCustomAction(custom(0),null);
            assertEquals(45,model.position);
            callback.onPause();assertFalse(model.playing);
            callback.onPlay();assertTrue("busy="+model.busy+" error="+model.error,model.playing);
            callback.onSkipToNext();flush(worker);
            assertEquals(second.url,model.current.url);
            assertTrue(action(PlaybackState.ACTION_SKIP_TO_PREVIOUS));
            assertEquals(PodService.Buttons.FWD,custom(0));
            service.onStartCommand(stale,0,2);assertTrue("busy="+model.busy+" error="+model.error,model.playing);
            callback.onSkipToPrevious();flush(worker);
            assertEquals(first.url,model.current.url);
        }finally{model.detach();controller.destroy();}
    }

    @Test public void remoteButtonsControlOnlyTheirPodcast()throws Exception{
        Application app=RuntimeEnvironment.getApplication();
        House house=House.get(app);
        Sonos.Room room=new Sonos.Room("RINCON_TEST","Kitchen","192.168.5.8","RINCON_TEST");
        house.rooms=Collections.singletonList(room);house.selected=room.id;
        volume=28;house.levels.put(room.id,volume);
        PodPlayer model=PodPlayer.get(app);model.detach();
        model.current=item("Alpha");model.target=room;model.remote=model.playing=true;
        source=model.current.url;
        PodcastStore.get(app).enqueue(item("Beta"));
        RemotePodService.start(app);
        Intent start=shadowOf(app).getNextStartedService();
        ServiceController<RemotePodService> controller=Robolectric.buildService(RemotePodService.class).create();
        RemotePodService service=controller.get();
        try{
            service.onStartCommand(start,0,1);
            assertTrue(action(PlaybackState.ACTION_SKIP_TO_NEXT));
            assertTrue(action(PlaybackState.ACTION_SEEK_TO));
            assertEquals(PodService.Buttons.REW,custom(0));
            assertEquals("remote.quieter",custom(1));assertEquals("remote.louder",custom(2));
            callback.onCustomAction(custom(2),null);flush(house.writer);
            assertEquals(30,volume);
            source="x-sonos-htastream:TV";
            callback.onCustomAction(custom(1),null);flush(house.writer);
            assertEquals(30,volume);
            callback.onSkipToNext();flush(house.control);
            assertEquals("Alpha",model.current.title);
            model.playing=false;
            shadowOf(Looper.getMainLooper()).idleFor(1300,TimeUnit.MILLISECONDS);
            assertEquals("remote.end",custom(1));
        }finally{model.detach();controller.destroy();}
    }
}

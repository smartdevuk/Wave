package uk.smartdev.wave;

import android.app.AlertDialog;
import android.app.Application;
import android.content.Intent;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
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
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowMediaPlayer;
import org.robolectric.shadows.util.DataSource;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static uk.smartdev.wave.ScreenTest.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w342dp-h740dp-xxhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
public class PodcastJumpTest {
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
    private static AlertDialog current() {
        AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(d.isShowing());
        return d;
    }
    private static void confirm(AlertDialog d) {
        d.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
    }
    private static void touch(View v,int action,float fraction) {
        long t=SystemClock.uptimeMillis();
        MotionEvent event=MotionEvent.obtain(t,t,action,v.getWidth()*fraction,v.getHeight()/2f,0);
        try { assertTrue(v.dispatchTouchEvent(event)); }
        finally { event.recycle(); }
    }
    private static void fields(View v,List<EditText> values) {
        if (v instanceof EditText) values.add((EditText)v);
        if (v instanceof ViewGroup) {
            ViewGroup parent=(ViewGroup)v;
            for(int i=0;i<parent.getChildCount();i++)fields(parent.getChildAt(i),values);
        }
    }
    private static void enter(AlertDialog d,String h,String m,String s) {
        List<EditText> values=new java.util.ArrayList<>();
        fields(d.getWindow().getDecorView(),values);
        assertEquals(3,values.size());
        values.get(0).setText(h); values.get(1).setText(m); values.get(2).setText(s);
    }

    @Test public void handlesCarDisplayFormatsAndRejectsInvalidTimes() {
        assertEquals(4520,PodcastJump.parse("1","15","20",5411));
        assertEquals(4520,PodcastJump.parse("","75","20",0));
        assertEquals(0,PodcastJump.parse("","","0",5));
        assertEquals(5410,PodcastJump.parse("1","30","10",5411));
        assertEquals("1:15:20",PodcastJump.time(4520));
        assertThrows(IllegalArgumentException.class,()->PodcastJump.parse("1","30","11",5411));
        assertThrows(IllegalArgumentException.class,()->PodcastJump.parse("","4","60",0));
        assertThrows(IllegalArgumentException.class,()->PodcastJump.parse("1","60","",0));
        assertThrows(IllegalArgumentException.class,()->PodcastJump.parse("","-1","",0));
        assertThrows(IllegalArgumentException.class,()->PodcastJump.parse("9999999999","","",0));
        assertThrows(IllegalArgumentException.class,()->PodcastJump.parse("","","",0));
    }

    @Test public void startAtOverridesSavedProgressAndJumpKeepsPauseAndUndo() throws Exception {
        Application app=RuntimeEnvironment.getApplication();
        PodcastStore.Episode e=episode();
        PodcastStore db=PodcastStore.get(app);
        db.progress(e,92);
        db.enqueue(e);
        PodPlayer p=PodPlayer.get(app);
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(e.url),new ShadowMediaPlayer.MediaInfo(e.duration*1000,20));
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a=c.get();
            a.house.prefs.edit().putBoolean("notified",true).apply();
            View root=a.getWindow().getDecorView();
            click(root,"Podcasts");
            root=(View)get(get(a,"podcasts"),"root");
            assertNotNull(action(root,"Jump to"));
            click(root,"Show episode details for "+e.title);
            click(current().getWindow().getDecorView(),"Start at");
            AlertDialog picker=current();
            click(picker.getWindow().getDecorView(),"Halfway · 45:05");
            assertEquals(92,p.position);
            confirm(picker);
            Intent intent=shadowOf(app).getNextStartedService();
            ServiceController<PodService> ctrl=Robolectric.buildService(PodService.class).create();
            try {
                ctrl.get().onStartCommand(intent,0,1);
                flush(p);
                shadowOf(Looper.getMainLooper()).idleFor(1200,TimeUnit.MILLISECONDS);
                assertTrue(p.error,p.playing);
                assertEquals(2705,p.position,2);
                click(root,"Pause podcast");
                int paused=p.position;
                // Scrolling down the queue can cancel a drag on the progress bar.
                View bar=action(root,"Episode position");
                bar.measure(spec(a.dp(275)),spec(a.dp(44)));
                bar.layout(0,0,a.dp(275),a.dp(44));
                touch(bar,MotionEvent.ACTION_DOWN,.20f);
                touch(bar,MotionEvent.ACTION_MOVE,.75f);
                assertTrue(bar.isPressed());
                touch(bar,MotionEvent.ACTION_CANCEL,.75f);
                assertEquals(paused,p.position);
                click(root,"Jump to");
                picker=current();
                enter(picker,"","91","");
                confirm(picker);
                assertTrue(picker.isShowing());
                assertEquals(paused,p.position);
                enter(picker,"","75","20");
                confirm(picker);
                assertFalse(picker.isShowing());
                assertFalse(p.playing);
                assertEquals(4520,p.position);
                assertEquals(4520,db.position(e));
                click(root,"Undo last seek");
                assertEquals(paused,p.position);
                assertFalse(p.playing);
                click(root,"Jump to");
                picker=current();
                click(picker.getWindow().getDecorView(),"Start");
                picker.cancel();
                assertEquals(paused,p.position);
                click(root,"Jump to");
                picker=current();
                enter(picker,"","3","");
                p.detach();
                confirm(picker);
                assertEquals(paused,db.position(e));
                // The publisher omitted the length. Only the decoder knows that
                // the requested start lies outside this file.
                e.duration=p.duration=0;
                p.play(e,null);
                p.seek(6000);
                Intent retry=shadowOf(app).getNextStartedService();
                ctrl.get().onStartCommand(retry,0,2);
                flush(p);
                shadowOf(Looper.getMainLooper()).idleFor(1200,TimeUnit.MILLISECONDS);
                assertFalse(p.playing);
                assertEquals("Choose a time before 1:30:11.",p.error);
                assertEquals(paused,p.position);
                assertEquals(paused,db.position(e));
            } finally { ctrl.destroy(); }
        }
    }

    @Config(shadows=PodcastJumpTest.Speaker.class,instrumentedPackages="uk.smartdev.wave")
    @Test public void roomSeeksWithFeedLengthOrNoLengthAndChecksTheActiveSource() throws Exception {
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
            WaveformBar bar=(WaveformBar)get(screen,"scrub");
            assertEquals(5411,bar.getMax());
            assertEquals(91,bar.getProgress());
            click(root,"Jump to");
            AlertDialog picker=current();
            click(picker.getWindow().getDecorView(),"Halfway · 45:05");
            confirm(picker);flush(p);
            assertEquals(Collections.singletonList(2705),seeks);
            assertEquals(2705,PodcastStore.get(a).position(p.current));
            assertFalse(p.playing);
            now.duration=p.current.duration=0;
            screen.refresh();
            assertEquals(View.GONE,((View)get(screen,"timeline")).getVisibility());
            assertEquals(View.VISIBLE,((View)get(screen,"podcastControls")).getVisibility());
            click(root,"Jump to");
            picker=current();
            enter(picker,"1","02","03");confirm(picker);flush(p);
            assertEquals(3723,p.position);
            click(root,"Back 15 seconds");flush(p);
            assertEquals(3708,p.position);
            click(root,"Forward 30 seconds");flush(p);
            assertEquals(3738,p.position);
            click(root,"Jump to");
            picker=current();
            enter(picker,"","2","");
            source="https://192.0.2.10/different.mp3";
            confirm(picker);flush(p);
            assertEquals(4,seeks.size());
            assertFalse(p.error.isEmpty());
            now.uri=source;
            screen.refresh();
            assertEquals(View.GONE,((View)get(screen,"podcastControls")).getVisibility());
        }
    }
}

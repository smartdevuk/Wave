package uk.smartdev.wave;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.View;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;
import static uk.smartdev.wave.ScreenTest.*;

/**
 * Exercise the main screens with fictional playback and library data.
 * Set SOYES_SCREENSHOTS to a directory to save the rendered images.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=35, qualifiers="w412dp-h915dp-xxhdpi")
public class ShowcaseTest {
    private File output;
    private MainActivity a;
    private static final String[] titles = {
        "Midnight Drive", "After Dark", "Fading Light", "Undertow",
        "Static Bloom", "Last Train Home", "Purple Rainfall", "Subways",
        "Sleepless", "Distant Voices"
    };
    private static final String[] artists = {
        "Arc Meridian", "Neon Atlas", "Prism Theory", "Sea Static",
        "Fever North", "Silver Coast", "Soft Frequencies", "Night Moves",
        "Glacier Lake", "Soft Signal"
    };
    private static final int[] art = {12,8,13,14,1,6,0,7,3,15};
    private static String cover(int n) {return "https://example.org/covers/"+n+".jpg";}

    @SuppressWarnings("unchecked")
    private static void covers() throws Exception {
        Field field=Artwork.class.getDeclaredField("cache");
        field.setAccessible(true);
        LruCache<String,Bitmap> cache=(LruCache<String,Bitmap>)field.get(null);
        Bitmap sheet;
        try(InputStream art=RuntimeEnvironment.getApplication().getAssets().open("sleeves.webp")) {
            sheet=BitmapFactory.decodeStream(art);
        }
        assertNotNull("Cover contact sheet", sheet);
        int tile=sheet.getWidth()/4;
        for(int i=0;i<16;i++) {
            Bitmap b=Bitmap.createBitmap(sheet,(i%4)*tile+4,(i/4)*tile+4,tile-8,tile-8);
            cache.put(cover(i),b);
        }
        sheet.recycle();
    }

    // The test's Activity and optional platform dialog both draw directly
    // to the same Canvas. Mirror Android's dim-behind and window centring.
    private void capture(String name, AlertDialog dialog) throws Exception {
        snapshot(a,name);
        View root=a.getWindow().getDecorView();
        int w=root.getWidth(),h=root.getHeight();
        Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(b);
        root.draw(canvas);
        if(dialog!=null) {
            View sheet=dialog.getWindow().getDecorView();
            sheet.measure(spec(w),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.AT_MOST));
            int height=sheet.getMeasuredHeight();
            sheet.layout(0,0,w,height);
            int alpha=Math.round(255*dialog.getWindow().getAttributes().dimAmount);
            canvas.drawColor(Color.argb(alpha,0,0,0));
            canvas.translate(0,(h-height)/2f);
            sheet.draw(canvas);
        }
        if(output!=null){
            try(FileOutputStream stream=new FileOutputStream(new File(output,name+".png"))){
                assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,stream));
            }
        }
        b.recycle();
    }
    private void capture(String name) throws Exception {capture(name,null);}

    private void videoPage() throws Exception {
        assertTrue(action(a.getWindow().getDecorView(),"Video").performClick());
        assertNotNull(action(a.getWindow().getDecorView(),"Open video"));
        assertNotNull(action(a.getWindow().getDecorView(),"Try the 20s clip"));
        capture(a.wide?"tablet-video":"video");
    }

    @Test public void renderApp() throws Exception {
        String folder=System.getenv("SOYES_SCREENSHOTS");
        if(folder!=null && !folder.isEmpty()) {
            output=new File(folder);
            assertTrue(output.isDirectory() || output.mkdirs());
        }
        covers();
        // Avoid sending discovery traffic or making requests to real speakers.
        House.get(RuntimeEnvironment.getApplication()).busy="Setting up sample rooms";
        MusicScreenTest.install(MusicScreenTest::result);
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()) {
            a=c.get();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(400,TimeUnit.MILLISECONDS);
            House h=a.house;
            h.prefs.edit().putBoolean(Artwork.ONLINE,false).apply();
            h.rooms=Collections.emptyList();
            call(a,"chooseTab",1);
            SonosScreen screen=(SonosScreen)get(a,"sonos");
            h.problem=h.busy="";
            h.selected="RINCON_A";
            h.rooms=Arrays.asList(new Sonos.Room("RINCON_A","Living Room","192.168.5.12","RINCON_A"),
                    new Sonos.Room("k","Kitchen","192.168.5.13","RINCON_A"),
                    new Sonos.Room("o","Office","192.168.5.14","o"),
                    new Sonos.Room("b","Bedroom","192.168.5.15","b"));
            h.levels.put("RINCON_A",32); h.levels.put("k",24); h.levels.put(House.GROUP,28);
            h.levels.put("o",18); h.levels.put("b",12);
            List<MusicCatalog.Entry> tracks=new ArrayList<>();
            List<Sonos.Item> items=new ArrayList<>();
            for(int i=0;i<titles.length;i++) {
                String uri="x-file-cifs://NAS/Music/album"+i+"/track.mp3";
                String album=i==1?"Nightfall":"Signals";
                String url=cover(art[i]);
                int seconds=i==1?316:204+(i*37)%70;
                tracks.add(new MusicCatalog.Entry("T"+i,titles[i],artists[i],album,url,uri,"track",false,seconds,i+1));
                items.add(new Sonos.Item(titles[i],artists[i],url,uri,"",i+1,artists[i],album,seconds));
            }
            WaveLists lists=WaveLists.get(a);
            String playlist=lists.create("Night Shift").id;
            lists.add(playlist,tracks.subList(0,8));
            String second=lists.create("Sunday Sessions").id;
            lists.add(second,tracks.subList(3,tracks.size()));
            MusicHistory history=MusicHistory.get(a);
            for(int i=0;i<7;i++)
                for(int count=0;count<16-2*i;count++)
                    history.record(tracks.get(i),System.currentTimeMillis()-count*86400000L,history.version());

            Sonos.Now now=new Sonos.Now();
            now.state="PLAYING"; now.title=titles[1]; now.album="Nightfall"; now.artist=artists[1];
            now.art=cover(8); now.duration=316; now.position=122; now.track=2; now.tracks=10;
            now.trackUri=tracks.get(1).uri; now.uri="x-rincon-queue:RINCON_A#0";
            now.queueMode=Sonos.QueueMode.NORMAL;
            set(screen,"polling",true); set(screen,"selected","RINCON_A|192.168.5.12");
            set(screen,"now",now); set(screen,"timestamp",SystemClock.elapsedRealtime());
            set(screen,"previewTrack",2); set(screen,"previewCount",10); set(screen,"previewDue",Long.MAX_VALUE);
            call(a,"render");
            call(screen,"presentQueue",new Sonos.QueuePage(items,10,"1"));
            Random random=new Random(7);
            float[] peaks=new float[112];
            for(int i=0;i<peaks.length;i++)peaks[i]=(float)(.13+random.nextDouble()*.61+.18*Math.cos(.13*i));
            ((WaveformBar)get(screen,"scrub")).setPeaks(peaks);
            assertNotNull(action(a.getWindow().getDecorView(),"Restart After Dark"));
            if(a.wide){
                assertNotNull(action(a.getWindow().getDecorView(),"Kitchen volume"));
                assertNotNull(action(a.getWindow().getDecorView(),"Quiet for a moment"));
                assertNotNull(action(a.getWindow().getDecorView(),"Scenes"));
                capture("tablet");
                videoPage();
                return;
            }
            capture("sonos");
            call(screen,"manageRooms");
            AlertDialog rooms=(AlertDialog)get(screen,"roomSheet");
            assertTrue(rooms.isShowing());
            capture("rooms",rooms);
            rooms.dismiss();
            new GroupPicker(a,ip->{
                if(ip.endsWith("12"))return now;
                Sonos.Now other=new Sonos.Now();
                other.uri="x-rincon-queue:sample#0";
                other.title=ip.endsWith("14")?titles[3]:titles[4];
                other.state=ip.endsWith("14")?"PLAYING":"PAUSED_PLAYBACK";
                return other;
            });
            AlertDialog picker=ShadowAlertDialog.getLatestAlertDialog();
            long timeout=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(!picker.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled()&&System.nanoTime()<timeout){
                Thread.sleep(20);Shadows.shadowOf(Looper.getMainLooper()).idle();
            }
            assertTrue(picker.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled());
            assertNotNull(action(picker.getWindow().getDecorView(),"Pause Living Room + Kitchen"));
            capture("house",picker);
            picker.dismiss();
            assertTrue(((View)get(screen,"cover")).performLongClick());
            AlertDialog save=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(save.isShowing());
            capture("save",save);
            save.dismiss();
            call(a,"chooseTab",0);
            capture("stream");
            videoPage();
            call(a,"chooseTab",0);
            assertNotNull(action(a.getWindow().getDecorView(),"Sync a local video"));
            a.listening.open();
            AlertDialog scenes=ShadowAlertDialog.getLatestAlertDialog();
            scenes.getListView().performItemClick(null,0,0);
            AlertDialog editor=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(editor.isShowing());
            assertNotNull(action(editor.getWindow().getDecorView(),"Kitchen level"));
            View window=editor.getWindow().getDecorView();
            ((android.widget.EditText)action(window,"Scene name")).setText("Sunday breakfast");
            ((android.widget.SeekBar)action(window,"Living Room level")).setProgress(21);
            ((android.widget.SeekBar)action(window,"Kitchen level")).setProgress(14);
            ((android.widget.Spinner)action(window,"Scene sleep timer")).setSelection(5);
            capture("scenes",editor);
            editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            String saved=h.prefs.getString("listeningScenes1","{}");
            org.json.JSONObject preset=new org.json.JSONObject(saved).getJSONObject("Sunday breakfast");
            assertEquals(45,preset.getInt("minutes"));
            assertEquals(21,preset.getInt("v:RINCON_A"));
            assertEquals(14,preset.getInt("v:k"));
            assertEquals(Presets.members(h),Listening.members(preset));
            assertFalse(saved.contains("192.168."));
            editor.dismiss();scenes.dismiss();

            PodcastStore store=PodcastStore.get(a);
            PodPlayer player=PodPlayer.get(a);
            for(int i=0;i<4;i++) {
                PodcastStore.Episode e=new PodcastStore.Episode();
                e.title=new String[]{"The Ghost Server","The city after midnight","Radio from the deep","The art of listening"}[i];
                e.show=new String[]{"Packet Trace","Out of Hours","Signal Radio","In Stereo"}[i];
                e.duration=new int[]{2880,2158,2256,1695}[i];
                e.date=1707312000000L+i*86400000L;
                e.art=e.showArt=cover(new int[]{9,11,10,4}[i]);
                e.feed="https://example.org/show/"+i;
                e.url="https://example.org/episode/"+i+".mp3";
                if(i==0) {
                    player.current=e; player.position=734; player.duration=e.duration;
                    player.playing=true; player.remote=false;
                } else store.enqueue(e);
            }
            call(a,"chooseTab",2);
            PodcastScreen podcasts=(PodcastScreen)get(a,"podcasts");
            podcasts.nowPlaying();
            capture("podcasts");
            assertTrue(podcasts.back());
            PodcastStore.Show series=new PodcastStore.Show();
            series.title=player.current.show;series.art=player.current.art;
            series.feed=player.current.feed;series.artist="Signal Radio";
            series.episodes.add(player.current);
            for(int i=1;i<=5;i++){
                PodcastStore.Episode episode=new PodcastStore.Episode();
                episode.title=new String[]{"The cable under the sea","Who owns the sky?",
                        "The last dial-up town","A quiet corner of the internet","The midnight broadcast"}[i-1];
                episode.feed=series.feed;episode.show=series.title;episode.art=series.art;
                episode.url="https://example.org/packet/"+i+".mp3";
                episode.duration=new int[]{1950,2322,2460,1725,2085}[i-1];
                episode.date=player.current.date-i*7*86400000L;
                series.episodes.add(episode);
            }
            call(podcasts,"openShow",series);
            capture("podcast-episodes");
            player.playing=false;

            call(a,"chooseTab",3);
            MusicScreen music=(MusicScreen)get(a,"music");
            music.loading=false;
            set(music,"picks",tracks);
            call(music,"redraw");
            assertNotNull(action(a.getWindow().getDecorView(),"Shuffle Rock"));
            capture("music");
            assertTrue(action(a.getWindow().getDecorView(),"Fit a mix to time").performClick());
            AlertDialog length=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(length.isShowing());
            assertEquals(8,length.getListView().getCount());
            length.getListView().performItemClick(null,1,1);
            AlertDialog style=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(style.isShowing());
            assertEquals("All songs",style.getListView().getItemAtPosition(0));
            style.dismiss();length.dismiss();
            call(music.hub,"openEditor",playlist);
            capture("playlist");
        }
    }
}

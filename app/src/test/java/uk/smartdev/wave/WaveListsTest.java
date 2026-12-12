package uk.smartdev.wave;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.WaveLists.Listing;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w342dp-h740dp-xxhdpi")
public class WaveListsTest {
    private static Entry entry(int i) {
        return new Entry("S:"+i,"Song "+i,"Artist "+i,"Album "+i,"",
                "x-file-cifs://nas/music/"+i+".flac","track",false,185,i,
                "<DIDL-Lite><item>"+i+"</item></DIDL-Lite>","UK indie",1999);
    }
    private static List<Entry> album(int count) {
        ArrayList<Entry> tracks=new ArrayList<>();
        for(int i=1;i<=count;i++)tracks.add(entry(i));
        return tracks;
    }

    @Test public void persistentOrder() {
        Context app=RuntimeEnvironment.getApplication();
        WaveLists db=new WaveLists(app);
        Listing first=db.create("  Sunday   morning ");
        assertEquals("Sunday morning",first.name);
        Listing second=db.create("My road trip");
        assertThrows(IllegalArgumentException.class,()->db.create("sunday morning"));
        assertThrows(IllegalArgumentException.class,()->db.create("\u00a0 "));
        assertThrows(IllegalArgumentException.class,()->db.rename(second.id,"SUNDAY Morning"));
        Entry folder=new Entry("A:ALBUM/99","Not a track","","","","x-rincon-playlist:99","album",true,0,0);
        assertEquals(2,db.add(first.id,Arrays.asList(entry(1),entry(1),entry(2),folder)));
        assertEquals(8,db.add(first.id,album(10)));
        assertEquals(0,db.add(first.id,album(3)));
        assertEquals(3,db.add(second.id,album(3)));
        Listing snapshot=db.find(first.id);
        assertEquals(10,snapshot.tracks.size());
        assertThrows(UnsupportedOperationException.class,()->snapshot.tracks.remove(0));
        assertTrue(db.move(first.id,entry(10).uri,1));
        assertTrue(db.move(first.id,entry(2).uri,9));
        assertTrue(db.remove(first.id,entry(3).uri));
        assertFalse(db.remove(first.id,entry(3).uri));
        assertFalse(db.move(first.id,entry(10).uri,-1));
        assertFalse(db.move(first.id,entry(2).uri,9));
        assertTrue(db.rename(first.id,"Late night 🎵"));
        assertEquals(1,db.add(first.id,Collections.singletonList(entry(11))));
        db.close();

        assertEquals(2,db.all().size());
        Listing saved=db.find(first.id);
        assertEquals("Late night 🎵",saved.name);
        assertEquals(10,saved.tracks.size());
        List<Integer> order=new ArrayList<>();
        for(Entry t:saved.tracks)order.add(t.track);
        assertEquals(Arrays.asList(1,10,4,5,6,7,8,9,2,11),order);
        assertEquals(entry(10).meta,saved.tracks.get(1).meta);
        assertEquals("UK indie",saved.tracks.get(1).genre);
        assertEquals(1999,saved.tracks.get(1).year);
        assertEquals(2,snapshot.tracks.get(1).track);
        assertTrue(db.delete(first.id));
        assertFalse(db.delete(first.id));
        assertNull(db.find(first.id));
        assertEquals(3,db.find(second.id).tracks.size());
        assertEquals(0,db.add(first.id,album(2)));
        assertTrue(db.delete(second.id));
        db.close();
    }

    private static View lookup(View v,String hint) {
        if (hint.contentEquals(v.getContentDescription()==null?"":v.getContentDescription()))return v;
        if (v instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++) {
                View hit=lookup(group.getChildAt(i),hint);
                if (hit!=null)return hit;
            }
        }
        return null;
    }
    private static void click(View root,String name) {
        View v=lookup(root,name);
        assertNotNull(name,v);
        assertTrue(name,v.performClick());
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    private static void select(int index) {
        AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(d.getListView().performItemClick(null,index,index));
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    private static void confirm() {
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    private static class Actions implements PlaylistScreen.Host {
        int start=-1;
        boolean back,shuffled,changed,browse;
        List<Entry> played;
        Entry copied;
        @Override public void copy(Entry song){copied=song;}
        @Override public void play(List<Entry> entries,int first,boolean shuffle){
            played=entries;start=first;shuffled=shuffle;
        }
        @Override public void back(){back=true;}
        @Override public void changed(){changed=true;}
        @Override public void browse(){browse=true;}
    }
    @Test public void detailControls() {
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a=controller.get();
            WaveLists db=new WaveLists(a);
            LinearLayout row=a.col();
            Actions actions=new Actions();
            Listing list=db.create("Driving");
            PlaylistScreen screen=new PlaylistScreen(a,row,db,actions);
            screen.open(list.id);
            click(row,"Browse music");assertTrue(actions.browse);
            db.add(list.id,album(33));
            screen.redraw();
            click(row,"Play from start");assertEquals(0,actions.start);
            assertFalse(actions.shuffled);
            click(row,"Shuffle playlist");assertTrue(actions.shuffled);
            click(row,"Next page");click(row,"Play from Song 33");
            assertEquals(32,actions.start);
            assertEquals(33,actions.played.size());
            assertFalse(actions.shuffled);
            View track=lookup(row,"Play from Song 32");
            assertTrue(track.performLongClick());
            select(1);
            assertTrue(actions.changed);
            assertEquals(32,db.find(list.id).tracks.get(30).track);
            assertEquals(31,actions.played.get(30).track);
            click(row,"Previous page");
            click(row,"Options for Song 1");
            AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();
            select(d.getListView().getCount()-1);
            assertEquals(33,db.find(list.id).tracks.size());
            confirm();
            assertEquals(32,db.find(list.id).tracks.size());
            assertNull(lookup(row,"Play from Song 1"));
            click(row,"Playlist options");
            select(1);
            d=ShadowAlertDialog.getLatestAlertDialog();
            EditText field=(EditText)lookup(d.getWindow().getDecorView(),"Playlist name");
            field.setText("  ");
            confirm();
            assertTrue(d.isShowing());
            assertNotNull(field.getError());
            field.setText("Evening drive");
            confirm();
            assertEquals("Evening drive",db.find(list.id).name);
            click(row,"Back to music");assertTrue(actions.back);
            click(row,"Playlist options");
            select(2);
            assertNotNull(db.find(list.id));
            confirm();
            assertNull(db.find(list.id));
            screen.destroy();
            db.close();
        }
    }
}

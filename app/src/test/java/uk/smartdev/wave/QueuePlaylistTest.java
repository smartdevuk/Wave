package uk.smartdev.wave;

import android.app.AlertDialog;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.ListView;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowToast;
import static org.junit.Assert.*;
import static uk.smartdev.wave.MusicScreenTest.*;

/** Exercise the actual queue, list picker, and SQLite without visiting Music first. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w360dp-h800dp-xxhdpi")
public class QueuePlaylistTest {
    private static String location(int n) {
        return n==3?"https://example.invalid/stream?token=private":"x-file-cifs://nas/music/"+n+".flac";
    }
    private static String rows(int first,int count) {
        StringBuilder xml=new StringBuilder("<DIDL-Lite xmlns:dc='http://purl.org/dc/elements/1.1/' "+
                "xmlns:upnp='urn:schemas-upnp-org:metadata-1-0/upnp/'>");
        for(int n=first;n<first+count;n++)xml.append("<item id='Q:0/"+n+"'><dc:title>Track "+n+"</dc:title>"+
                "<dc:creator>Band &amp; Co</dc:creator><upnp:album>Songs</upnp:album>"+
                "<upnp:class>object.item.audioItem.musicTrack</upnp:class>"+
                "<res duration='0:04:20'>"+location(n)+"</res><resMD>private</resMD></item>");
        return Sonos.escaped(xml.append("</DIDL-Lite>").toString());
    }
    private static String reply(String action,String xml) {
        if("GetTransportInfo".equals(action))return "<CurrentTransportState>PLAYING</CurrentTransportState>";
        if("GetTransportSettings".equals(action))return "<PlayMode>NORMAL</PlayMode>";
        if("GetMediaInfo".equals(action))return "<CurrentURI>x-rincon-queue:RINCON_A#0</CurrentURI><NrTracks>20</NrTracks>";
        if("GetPositionInfo".equals(action))return "<Track>2</Track><TrackDuration>0:04:20</TrackDuration>"+
                "<RelTime>0:01:05</RelTime><TrackURI>"+location(2)+"</TrackURI><TrackMetaData>"+rows(2,1)+"</TrackMetaData>";
        if("Browse".equals(action) && "Q:0".equals(tag(xml,"ObjectID"))){
            int from=Integer.parseInt(tag(xml,"StartingIndex"));
            int count=Math.min(20-from,Integer.parseInt(tag(xml,"RequestedCount")));
            return "<TotalMatches>20</TotalMatches><NumberReturned>"+count+"</NumberReturned><Result>"+
                    rows(from+1,count)+"</Result><UpdateID>1</UpdateID>";
        }
        return result(action,xml);
    }
    private static AlertDialog dialog(){
        AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(d.isShowing());
        return d;
    }
    private static void choose(int pos,String label){
        ListView list=dialog().getListView();
        assertEquals(label,list.getAdapter().getItem(pos).toString());
        assertTrue(list.performItemClick(null,pos,pos));
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    private static void create(String name){
        AlertDialog d=dialog();
        EditText field=(EditText)find(d.getWindow().getDecorView(),null,EditText.class);
        field.setText(name);
        assertTrue(d.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
    }

    @Test public void saveFromPreviewMenuListAndCoverWhileStayingOnSonos() throws Exception {
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=c.get();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(300,TimeUnit.MILLISECONDS);
            List<String> writes=new CopyOnWriteArrayList<>();
            install((action,xml)->{
                if(!action.startsWith("Get") && !"Browse".equals(action))writes.add(action);
                return reply(action,xml);
            });
            a.house.problem=a.house.busy="";
            a.house.selected="RINCON_A";
            a.house.rooms=Collections.singletonList(new Sonos.Room("RINCON_A","Kitchen","192.168.5.12","RINCON_A"));
            a.showSonos();
            View root=a.getWindow().getDecorView();
            WaveLists lists=WaveLists.get(a);
            await(()->find(root,"Restart Track 2",null)!=null);
            assertNull(a.musicIndex());
            assertTrue(find(root,"Play queue track 1, Track 1",null).performLongClick());
            create("Favourites");
            String id=lists.all().get(0).id;
            await(()->lists.find(id).tracks.size()==1);
            MusicCatalog.Entry saved=lists.find(id).tracks.get(0);
            assertEquals(location(1),saved.uri);
            assertEquals("Songs",saved.album);
            assertEquals("Band & Co",saved.artist);
            assertEquals(260,saved.duration);
            assertTrue(saved.meta.contains("Band &amp; Co"));
            assertTrue(saved.meta.contains(location(1)));
            assertFalse(saved.meta.contains("Q:0"));
            assertFalse(saved.meta.contains("private"));
            assertFalse(find(root,"Play queue track 3, Track 3",null).isLongClickable());

            click(root,"View full queue");
            AlertDialog queue=dialog();
            View panel=queue.getWindow().getDecorView();
            await(()->find(panel,null,ListView.class)!=null);
            ListView list=(ListView)find(panel,null,ListView.class);
            list.setSelection(10);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            int first=list.getFirstVisiblePosition();
            View row=list.getAdapter().getView(10,null,list);
            assertTrue(list.getOnItemLongClickListener().onItemLongClick(list,row,10,10));
            choose(0,"Favourites");
            await(()->lists.find(id).tracks.size()==2);
            assertEquals(location(11),lists.find(id).tracks.get(1).uri);
            assertTrue(queue.isShowing());
            click(row,"Options for Track 11");
            choose(0,"Add to playlist");
            choose(0,"Favourites   ✓");
            await(()->"Already in Favourites".equals(ShadowToast.getTextOfLatestToast()));
            assertEquals(2,lists.find(id).tracks.size());
            assertTrue(queue.isShowing());
            assertEquals(first,list.getFirstVisiblePosition());
            assertSame(list,find(panel,null,ListView.class));

            assertTrue(list.getOnItemLongClickListener().onItemLongClick(list,row,10,10));
            dialog().cancel();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(queue.isShowing());
            assertEquals(first,list.getFirstVisiblePosition());

            View stream=list.getAdapter().getView(2,null,list);
            click(stream,"Options for Track 3");
            assertEquals("Move up",dialog().getListView().getAdapter().getItem(0));
            dialog().dismiss();
            queue.dismiss();
            assertTrue(find(root,"Album cover, Track 2",null).performLongClick());
            choose(1,"+  New playlist");
            create("Later");
            await(()->lists.all().size()==2 && lists.all().get(1).tracks.size()==1);
            assertEquals(location(2),lists.all().get(1).tracks.get(0).uri);
            assertTrue(writes.toString(),writes.isEmpty());
            assertEquals(1,tab(a));
            assertNull(a.musicIndex());
            // Verify the newly saved songs through their normal Music tab controls.
            click(root,"Music");
            await(()->find(root,"Play Favourites from start",null)!=null);
            await(()->find(root,"Play Later from start",null)!=null);
        }
    }

    @Test public void matchingCachedEntrySurvivesRestartWithoutQueueMetadata() throws Exception {
        Sonos.Room room=new Sonos.Room("RINCON_A","Kitchen","192.168.5.12","RINCON_A");
        MusicCatalog.Entry indexed=new MusicCatalog.Entry("S:/1","Indexed title","Artist","Album",
                "http://"+room.ip+":1400/getaa?i=1",location(1),"track",false,240,7,"private","Indie",1998);
        LibraryIndex index=new LibraryIndex(RuntimeEnvironment.getApplication(),null,(ip,id,offset,limit)->{
            List<MusicCatalog.Entry> rows=MusicCatalog.TRACKS.equals(id)?Collections.singletonList(indexed):Collections.emptyList();
            return new MusicCatalog.Page(rows,rows.size(),"3");
        });
        try{
            index.start(room,true);
            await(()->!index.state().busy);
            assertTrue(index.state().error,index.state().complete);
            MusicCatalog.Entry track=WaveLists.fromQueue(new Sonos.Item("Temporary","","",location(1),"private",4),index);
            WaveLists db=new WaveLists(RuntimeEnvironment.getApplication());
            String id=db.create("Saved").id;
            assertEquals(1,db.add(id,Collections.singletonList(track)));
            db.close();
            try(WaveLists reopened=new WaveLists(RuntimeEnvironment.getApplication())){
                MusicCatalog.Entry saved=reopened.find(id).tracks.get(0);
                assertEquals(indexed.title,saved.title);
                assertEquals(indexed.artist,saved.artist);
                assertEquals(indexed.album,saved.album);
                assertEquals(indexed.art,saved.art);
                assertEquals(indexed.genre,saved.genre);
                assertEquals(indexed.year,saved.year);
                assertEquals(indexed.duration,saved.duration);
                assertEquals(indexed.track,saved.track);
                assertFalse(saved.meta.contains("private"));
                assertTrue(saved.meta.contains(location(1)));
            }
        }finally{index.close();}
    }
    @Test public void rejectProviderAndCredentialUris(){
        for(String uri:new String[]{location(3),"x-sonos-spotify:spotify%3atrack%3atest",
                "x-file-cifs://a:b@host/file","x-file-cifs://host/file?token=abc",""}){
            assertNull(WaveLists.fromQueue(new Sonos.Item("Track","Artist","",uri,"",1),null));
        }
    }
}

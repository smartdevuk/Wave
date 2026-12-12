package uk.smartdev.wave;

import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import uk.smartdev.wave.MusicCatalog.Entry;
import static org.junit.Assert.*;
import static uk.smartdev.wave.MusicScreenTest.*;

/** Exercise both rankings against the real listening database and local chart matcher. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35, qualifiers="w342dp-h740dp-xxhdpi")
public class RankedPlaybackTest {
    private final List<Entry> hits=new ArrayList<>();
    private final List<String> queue=new CopyOnWriteArrayList<>(Collections.singletonList("Earlier song"));
    private final List<String> playback=new CopyOnWriteArrayList<>();

    private String reply(String action,String xml) {
        switch(action) {
            case "Browse":
                String id=tag(xml,"ObjectID");
                if ("Q:0".equals(id))
                    return "<TotalMatches>"+queue.size()+"</TotalMatches><NumberReturned>1</NumberReturned>";
                if (!MusicCatalog.TRACKS.equals(id))break;
                int start=Integer.parseInt(tag(xml,"StartingIndex"));
                int count=Math.min(4,hits.size()-start);
                StringBuilder didl=new StringBuilder("<DIDL-Lite xmlns:dc='urn:dc' xmlns:upnp='urn:upnp'>");
                // The speaker's page order must not dictate the order of UK hits.
                for(int i=start;i<start+count;i++) {
                    Entry e=hits.get(hits.size()-1-i);
                    didl.append("<item id='").append(e.id).append("'><dc:title>").append(Sonos.escaped(e.title))
                        .append("</dc:title><dc:creator>").append(Sonos.escaped(e.artist))
                        .append("</dc:creator><upnp:class>object.item.audioItem.musicTrack</upnp:class><res>")
                        .append(e.uri).append("</res></item>");
                }
                return "<Result>"+Sonos.escaped(didl.append("</DIDL-Lite>").toString())
                        +"</Result><NumberReturned>"+count+"</NumberReturned><TotalMatches>"+hits.size()+"</TotalMatches>";
            case "AddMultipleURIsToQueue":
            case "AddURIToQueue":
                int first=queue.size()+1;
                String[] added=action.equals("AddURIToQueue")?new String[]{tag(xml,"EnqueuedURI")}
                        :tag(xml,"EnqueuedURIs").split(" ");
                queue.addAll(Arrays.asList(added));
                return "<FirstTrackNumberEnqueued>"+first+"</FirstTrackNumberEnqueued><NumTracksAdded>"
                        +added.length+"</NumTracksAdded><NewQueueLength>"+queue.size()+"</NewQueueLength>";
            case "SetPlayMode":playback.add(tag(xml,"NewPlayMode"));break;
            case "Seek":playback.add(tag(xml,"Unit")+" "+tag(xml,"Target"));break;
            case "Play":
            case "RemoveAllTracksFromQueue":playback.add(action);break;
        }
        return result(action,xml);
    }

    private static void collect(View view,List<String> rows) {
        String description=String.valueOf(view.getContentDescription());
        if(description.startsWith("Play ") && description.contains(" by "))rows.add(description);
        if(view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)collect(group.getChildAt(i),rows);
        }
    }
    private static void assertRows(View root,List<Entry> tracks) {
        List<String> expected=new ArrayList<>(),actual=new ArrayList<>();
        for(Entry e:tracks)expected.add("Play "+e.title+" by "+e.artist);
        collect(root,actual);
        assertEquals(expected,actual);
    }

    private void checkRanking(MainActivity a,View root,List<Entry> tracks)throws Exception {
        String more="View all ("+tracks.size()+")";
        await(()->find(root,more,null)!=null);
        assertRows(root,tracks.subList(0,5));
        assertNotNull(find(root,"Play all",null));
        click(root,more);
        assertRows(root,tracks);
        assertNull(find(root,more,null));
        assertNotNull(find(root,"Save selection to playlist",null));
        assertNotNull(find(root,"Shuffle",null));
        assertNotNull(find(root,"Play all",null));
        click(root,"Back to music");
        assertRows(root,tracks.subList(0,5));

        // Play straight from the five-row preview, across the 16-song SOAP boundary.
        playback.clear();
        List<String> expected=new ArrayList<>(queue);
        int first=expected.size()+1;
        for(Entry e:tracks)expected.add(e.uri);
        click(root,"Play all");
        await(()->tab(a)==1 && queue.size()>=expected.size());
        assertEquals(expected,queue);
        assertEquals(Arrays.asList("NORMAL","TRACK_NR "+first,"Play"),playback);
        a.onBackPressed();
        await(()->tab(a)==3 && find(root,more,null)!=null);
    }

    @Test public void previewExpandAndPlayFullRankingsInOrder() throws Exception {
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity a=controller.get();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(300,TimeUnit.MILLISECONDS);
            for(ChartMatch.Song song:HitCharts.read(a,0).songs.subList(0,20)) {
                int index=hits.size();
                hits.add(new Entry("S:/song"+index,song.title,song.artist,"","",
                        "x-file-cifs://media/music/"+index+".mp3","track",false,210,index));
            }
            // Make local history differ from both the chart and the speaker's order.
            List<Entry> history=new ArrayList<>(hits.subList(0,18));
            Collections.rotate(history,7);
            MusicHistory db=MusicHistory.get(a);
            long now=System.currentTimeMillis();
            for(int i=history.size()-1;i>=0;i--)
                for(int play=0;play<history.size()-i;play++)db.record(history.get(i),now,db.version());
            install(this::reply);
            a.house.problem=a.house.busy="";
            a.house.selected="RINCON_A";
            a.house.rooms=Collections.singletonList(new Sonos.Room("RINCON_A","Kitchen","192.168.5.12","RINCON_A"));
            View root=a.getWindow().getDecorView();
            click(root,"Music");
            checkRanking(a,root,history);
            click(root,"UK hits");
            checkRanking(a,root,hits);
        }
    }
}

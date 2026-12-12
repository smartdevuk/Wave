package uk.smartdev.wave;

import android.content.Context;
import android.content.ContextWrapper;
import java.io.File;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.MusicCatalog.Page;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class ChartLibrariesTest {
    private static LibraryIndex library(Context app,String home,String ip,String... records){
        Context phone=new ContextWrapper(app){
            @Override public Context getApplicationContext(){return this;}
            @Override public File getDatabasePath(String name){return super.getDatabasePath(home+"-"+name);}
        };
        List<Entry> albums=new ArrayList<>();
        for(String record:records){
            String[] tags=record.split("/");
            String id="A:ALBUM/"+home+"/"+albums.size();
            String art=albums.isEmpty()?"http://"+ip+":1400/getaa?img="+home:"";
            albums.add(new Entry(id,tags[1],tags[0],"",art,"x-rincon-playlist:"+home+"#"+id,
                    "album",true,0,0));
        }
        LibraryIndex index=new LibraryIndex(phone,null,(host,id,offset,limit)->{
            List<Entry> rows=MusicCatalog.ALBUMS.equals(id)?albums:Collections.emptyList();
            return new Page(rows,rows.size(),"1");
        });
        index.start(new Sonos.Room(home,"Living room",ip,home),false);
        return index;
    }

    @Test public void sameChartUsesEachPhonesOwnIndexAndPlaybackLinks()throws Exception{
        Context app=RuntimeEnvironment.getApplication();
        PopularAlbums chart=PopularAlbums.read(app);
        LibraryIndex first=library(app,"RINCON_A","192.168.1.10",
                "Arctic Monkeys/AM","Ed Sheeran/Divide","Unrelated Artist/21");
        LibraryIndex second=library(app,"RINCON_B","192.168.2.10",
                "Adele/21","Adele/25","Coldplay/Parachutes","Taylor Swift/Lover","The Weeknd/Starboy",
                "Fleetwood Mac/Rumours (2004 Remaster)","Nirvana/Nevermind","Drake/Views",
                "Michael Jackson/Thriller","Unrelated Artist/AM");
        try{
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while((first.state().busy || second.state().busy) && System.nanoTime()<deadline)Thread.sleep(5);
            assertTrue(first.state().error,first.state().complete);
            assertTrue(second.state().error,second.state().complete);
            List<Entry> small=first.albums(chart),large=second.albums(chart);
            assertEquals(2,small.size());
            assertEquals(9,large.size());
            assertEquals("AM",small.get(0).title);
            assertEquals("http://192.168.1.10:1400/getaa?img=RINCON_A",small.get(0).art);
            assertEquals("21",large.get(0).title);
            assertEquals("http://192.168.2.10:1400/getaa?img=RINCON_B",large.get(0).art);
            Entry alias=small.get(1);
            assertEquals("",alias.art);
            assertEquals(chart.cover("÷","Ed Sheeran").thumbnail,chart.cover(alias.title,alias.artist).thumbnail);
            assertNull(chart.cover("AM","Unrelated Artist"));
            checkPicks(chart,small,"RINCON_A",2);
            checkPicks(chart,large,"RINCON_B",8);
        }finally{first.close();second.close();}
    }

    private static void checkPicks(PopularAlbums chart,List<Entry> library,String home,int count){
        Set<Entry> picks=new HashSet<>(chart.picks(library));
        assertEquals(count,picks.size());
        assertTrue(library.containsAll(picks));
        for(Entry album:picks){
            assertTrue(album.id.startsWith("A:ALBUM/"+home+"/"));
            assertEquals("x-rincon-playlist:"+home+"#"+album.id,album.uri);
            assertTrue(chart.cover(album.title,album.artist).thumbnail.startsWith("https://"));
        }
    }
}

package uk.smartdev.wave;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import uk.smartdev.wave.MusicCatalog.Entry;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class PopularAlbumsTest {
    private static Entry album(String title,String artist){
        return new Entry("A:ALBUM/"+title,title,artist,"","","x-rincon-playlist:x","album",true,0,0);
    }

    @Test public void chartSnapshotAndRandomSubset() throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        PopularAlbums chart=PopularAlbums.read(c);
        List<Entry> entries=new ArrayList<>();
        Set<String> thumbnails=new HashSet<>();
        try(BufferedReader in=new BufferedReader(new InputStreamReader(
                c.getAssets().open("charts/albums.tsv"),StandardCharsets.UTF_8))){
            String line;
            while((line=in.readLine())!=null){
                String[] fields=line.split("\t");
                Entry e=album(fields[1],fields[0]);
                assertTrue(line,chart.matches(e));
                PopularAlbums.Cover cover=chart.cover(e.title,e.artist);
                assertNotNull(line,cover);
                assertEquals(e.title,cover.title);
                assertTrue(line,cover.link.startsWith("https://"));
                assertTrue(line,thumbnails.add(cover.thumbnail));
                entries.add(e);
            }
        }
        assertEquals(100,entries.size());
        assertEquals(100,thumbnails.size());
        List<Entry> matched=chart.find(entries);
        assertSame(entries.get(0),matched.get(0));
        List<Entry> sample=chart.picks(entries);
        assertEquals(8,sample.size());
        assertEquals(8,new HashSet<>(sample).size());
        assertTrue(matched.containsAll(sample));
        assertEquals(100,entries.size());
        assertTrue(chart.picks(Collections.emptyList()).isEmpty());
    }
    @Test public void matchRealFoldersAndPreserveVersions() throws Exception {
        PopularAlbums chart=PopularAlbums.read(RuntimeEnvironment.getApplication());
        Entry track=new Entry("S:/123","Numb","Linkin Park","Meteora","","x-file-cifs://a/123","track",false,190,1);
        Entry alt=album("Meteora (20th Anniversary Edition)","Linkin Park");
        Entry rock=album("AM [Deluxe Edition]","Arctic Monkeys");
        Entry singles=album("AM","Unrelated artist");
        List<Entry> all=Arrays.asList(track,alt,rock,singles,album("AM","Arctic Monkeys"));
        assertTrue(chart.matches(track));
        assertEquals(Arrays.asList(rock,alt),chart.find(all));
        assertEquals(2,chart.picks(all).size());
        assertTrue(chart.matches("Rumours (2004 Remaster) [Disc 1]","Fleetwood Mac"));
        assertTrue(chart.matches("Starboy - Deluxe Edition","Weeknd, The"));
        assertTrue(chart.matches("MANANA SERA BONITO","Karol G"));
        assertTrue(chart.matches("÷ (Deluxe)","Ed Sheeran"));
        assertTrue(chart.matches("Divide","Ed Sheeran"));
        assertTrue(chart.matches("?","XXXTENTACION"));
        assertFalse(chart.matches("","XXXTENTACION"));
        assertFalse(chart.matches("= (Deluxe)","Ed Sheeran"));
        assertFalse(chart.matches("AM (Live)","Arctic Monkeys"));
        assertFalse(chart.matches("Rumours","Various Artists"));
        assertFalse(chart.matches("1989 (Taylor’s Version)","Taylor Swift"));
        assertFalse(chart.matches("AM",null));
        assertSame(chart.cover("Rumours","Fleetwood Mac"),chart.cover("Rumours (2004 Remaster) [Disc 1]","Fleetwood Mac"));
        assertSame(chart.cover("÷","Ed Sheeran"),chart.cover("Divide","Ed Sheeran"));
        assertNotSame(chart.cover("SOS","SZA"),chart.cover("SOS Deluxe: LANA","SZA"));
        assertNull(chart.cover("1989 (Taylor’s Version)","Taylor Swift"));
        assertNull(chart.cover("AM","Unrelated artist"));
    }
}

package uk.smartdev.wave;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class HitChartsTest {
    @Test public void archiveByFirstAppearance() throws Exception {
        android.content.Context c=RuntimeEnvironment.getApplication();
        HitCharts.Ranking nineties=HitCharts.read(c,0),eighties=HitCharts.read(c,1);
        assertEquals(1621,nineties.songs.size());
        assertEquals(1392,eighties.songs.size());
        assertEquals(9189,HitCharts.read(c,8).songs.size());
        assertTrue(nineties.songs.stream().anyMatch(s->s.title.equals("Love Is All Around") && s.artist.equals("Wet Wet Wet")));
        assertTrue(eighties.songs.stream().anyMatch(s->s.title.equals("Relax") && s.artist.equals("Frankie Goes to Hollywood")));
        String data="1992-01-01\tQuiet\tArtist\t1\n1995-02-03\tPopular\tArtist\t2\n1982-02-03\tOld\tXYZ\t3";
        assertEquals("Popular",HitCharts.archive(new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8)),"199").songs.get(0).title);
    }
    @Test public void currentChartReleaseDatesRetainOrder() throws Exception {
        LocalDate today=LocalDate.of(2026,12,12);
        String json="{feed:{results:[{name:'Old',artistName:'A',releaseDate:'1992-10-11'},"
            +"{name:'Recent',artistName:'B',releaseDate:'2021-12-12'},"
            +"{name:'Unknown',artistName:'C'},{name:'Today',artistName:'D',releaseDate:'2026-12-12'},"
            +"{name:'Boundary',artistName:'E',releaseDate:'2025-12-12'},"
            +"{name:'Future',artistName:'F',releaseDate:'2027-01-01'}]}}";
        assertEquals(6,HitCharts.live(json,HitCharts.LIVE,today).songs.size());
        assertEquals(2,HitCharts.live(json,HitCharts.LIVE+1,today).songs.size());
        HitCharts.Ranking five=HitCharts.live(json,HitCharts.LIVE+2,today);
        assertEquals(3,five.songs.size());
        assertEquals("Recent",five.songs.get(0).title);
        assertEquals("Boundary",five.songs.get(2).title);
        assertThrows(IOException.class,()->HitCharts.live("{}",HitCharts.LIVE,today));
    }
}

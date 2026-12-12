package uk.smartdev.wave;

import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import uk.smartdev.wave.PodcastStore.Episode;
import uk.smartdev.wave.PodcastStore.Show;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class PodcastStoreTest {
    static final String FEED="https://podcasts.example.org/news/feed.rss?region=gb&lang=en";
    static final String RSS="<rss version='2.0' xmlns:itunes='urn:test' xmlns:psc='urn:chapter'>"
            +"<channel><title>Food &amp; drink</title><itunes:author>Sam</itunes:author>"
            +"<itunes:image href='../cover.jpg'/><description><![CDATA[<b>Hello</b> world!]]></description>"
            +"<item><guid>older</guid><title>Previous</title><pubDate>Wed, 09 Dec 2026 11:00:00 +0000</pubDate>"
            +"<description><![CDATA[The <a href='a'>link</a> goes here]]></description>"
            +"<itunes:duration>01:02:03</itunes:duration><itunes:episode>12</itunes:episode>"
            +"<enclosure url='older.mp3?ss=1&amp;t=42' type='audio/mpeg'/>"
            +"<psc:chapters><psc:chapter start='00:03:12.2' title='Middle'/></psc:chapters></item>"
            +"<item><title>Newer</title><pubDate>Fri, 11 Dec 2026 11:00:00 GMT</pubDate><itunes:episode>13</itunes:episode>"
            +"<enclosure url='/newer.m4a' type='audio/mp4'/></item>"
            +"<item><title>Trailer</title><pubDate>Thu, 10 Dec 2026 11:00:00 GMT</pubDate>"
            +"<itunes:episodeType>Trailer</itunes:episodeType><enclosure url='/trailer.mp3'/></item>"
            +"<item><title>Download link missing</title></item></channel></rss>";
    static final String ATOM="<feed xmlns='http://www.w3.org/2005/Atom'><title>Wildlife</title>"
            +"<author><name>Jo</name></author><logo>https://static.example.org/cover.png</logo>"
            +"<entry><title>Hives</title><updated>2026-10-01T07:29:01+00:00</updated>"
            +"<link rel='enclosure' href='../hives.mp3' type='audio/mpeg'/></entry></feed>";
    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    private static Show parse(String xml) throws IOException {
        return PodcastStore.parseFeed(bytes(xml),FEED,new URL(FEED));
    }
    @Test public void rssAndAtom() throws Exception {
        Show s=parse(RSS);
        assertEquals("Food & drink",s.title);
        assertEquals("Sam",s.artist);
        assertEquals("https://podcasts.example.org/cover.jpg",s.art);
        assertEquals("Hello world!",s.description);
        assertEquals(3,s.episodes.size());
        Episode first=s.episodes.get(0);
        assertEquals("Newer",first.title);
        assertEquals("https://podcasts.example.org/newer.m4a",first.url);
        assertEquals("trailer",s.episodes.get(1).type);
        Episode last=s.episodes.get(2);
        assertEquals("Previous",last.title);
        assertTrue(last.date>0);
        assertEquals("The link goes here",last.description);
        assertEquals("https://podcasts.example.org/news/older.mp3?ss=1&t=42",last.url);
        assertEquals(3723,last.duration);
        assertEquals("Middle",last.chapters.get(192));
        Episode saved=PodcastStore.decode(PodcastStore.encode(last));
        assertNotNull(saved);
        assertEquals(last.chapters,saved.chapters);
        Show atom=parse(ATOM);
        assertEquals("Jo",atom.artist);
        assertEquals("https://static.example.org/cover.png",atom.episodes.get(0).art);
        assertEquals("https://podcasts.example.org/hives.mp3",atom.episodes.get(0).url);
        assertTrue(atom.episodes.get(0).date>0);
    }
    @Test public void episodeArt() throws Exception {
        Show show=parse(RSS.replace("<title>Newer</title>","<title>Newer</title><itunes:image href='https://example.org/episode.jpg'/><media:thumbnail xmlns:media='urn:media' url='small.jpg'/>")
                .replace("<title>Previous</title>","<title>Previous</title><podcast:images xmlns:podcast='urn:p' srcset='/cover300.jpg 300w, /cover2400.jpg 2400w'/>"));
        Episode fresh=show.episodes.get(0);
        assertEquals("https://example.org/episode.jpg",fresh.art);
        assertEquals("https://podcasts.example.org/cover.jpg",fresh.showArt);
        assertEquals(show.art,show.episodes.get(1).art);
        assertEquals("https://podcasts.example.org/cover300.jpg",show.episodes.get(2).art);
        Episode restored=PodcastStore.decode(PodcastStore.encode(fresh));
        assertEquals(fresh.art,restored.art);
        assertEquals(fresh.showArt,restored.showArt);
    }
    @Test public void opmlQueueAndProgress() throws Exception {
        PodcastStore db=PodcastStore.get(RuntimeEnvironment.getApplication());
        assertTrue(db.shows().isEmpty());
        assertNull(db.recent());
        Show s=parse(RSS);
        db.subscribe(s);
        Episode newest=s.episodes.get(0), older=s.episodes.get(2);
        db.progress(older,65);
        assertEquals(65,db.position(older));
        assertEquals(older,db.recent());
        db.mark(older,65); db.mark(older,13); db.mark(older,65);
        assertEquals(Arrays.asList(13,65),db.marks(older));
        db.unmark(older,13);
        assertEquals(Collections.singletonList(65),db.marks(older));
        assertEquals(newest,db.next(older,true));
        assertNull(db.next(newest,true));
        db.played(newest,true); assertNull(db.next(older,true)); db.played(newest,false);
        db.enqueue(older); db.enqueue(newest); db.enqueue(older); db.move(1,0);
        assertEquals(2,db.queue().size());
        assertEquals(newest.url,db.queue().get(0).url);
        assertEquals(newest.url,db.next(older,false).url);
        db.dequeue(newest); assertNull(db.next(older,false)); db.dequeue(older);
        db.played(older,true); assertEquals(0,db.position(older));
        assertTrue(db.played(older));
        db.progress(older,62); assertFalse(db.played(older));
        ByteArrayOutputStream out=new ByteArrayOutputStream(); db.exportOpml(out);
        db.unsubscribe(FEED);
        assertEquals(1,db.importOpml(new ByteArrayInputStream(out.toByteArray())));
        assertEquals(0,db.importOpml(new ByteArrayInputStream(out.toByteArray())));
        assertEquals(FEED,db.shows().get(0).feed);
        assertEquals(s.title,db.shows().get(0).title);
        assertEquals(62,db.position(older));
        assertTrue(db.wifiOnly()); db.wifiOnly(false); assertFalse(db.wifiOnly());
    }
    @Test public void directoryAndLimits() throws Exception {
        List<Show> hits=PodcastStore.parseDirectory("{'results':[{'feedUrl':'https://example.org/podcast.rss',"
            +"'collectionName':'Food','artistName':'Jo'},{'feedUrl':'file:///etc/local'}]}");
        assertEquals(1,hits.size());
        assertEquals("Food",hits.get(0).title);
        assertThrows(IOException.class,()->parse("<!DOCTYPE rss [<!ENTITY name 'no'>]>"+RSS));
        assertThrows(IOException.class,()->parse(RSS.replace("older.mp3","file:///abc").replace("/newer.m4a","file:///abc").replace("/trailer.mp3","file:///abc")));
        assertThrows(IOException.class,()->PodcastStore.resolve("https://127.0.0.1/audio.mp3"));
        assertThrows(IOException.class,()->PodcastStore.resolve("http://192.168.1.12/test"));
        assertThrows(IOException.class,()->PodcastStore.resolve("https://[::1]/test"));
        assertThrows(IOException.class,()->PodcastStore.resolve("https://user:password@some.example/test"));
        assertThrows(IOException.class,()->PodcastStore.resolve("file:///a"));
    }
}

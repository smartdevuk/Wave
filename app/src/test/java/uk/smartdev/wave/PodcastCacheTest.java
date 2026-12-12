package uk.smartdev.wave;

import java.io.*;
import java.net.*;
import java.lang.reflect.*;
import java.util.Arrays;
import java.util.concurrent.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import uk.smartdev.wave.PodcastStore.Episode;
import uk.smartdev.wave.PodcastStore.Show;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class PodcastCacheTest {
    void drain(PodcastStore db) throws Exception {
        Field f=PodcastStore.class.getDeclaredField("disk");f.setAccessible(true);
        ((ExecutorService) f.get(db)).submit(()->{}).get(5,TimeUnit.SECONDS);
    }
    @Test public void offline() throws Exception {
        byte[] data=new byte[2100000];
        new java.util.Random(234).nextBytes(data);
        URL.setURLStreamHandlerFactory(protocol -> !"https".equals(protocol)?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL url) {
                return new HttpURLConnection(url) {
                    public boolean usingProxy(){return false;}
                    public void disconnect(){}
                    public void connect(){}
                    public int getResponseCode(){return 200;}
                    public String getContentType(){return "audio/mpeg";}
                    public long getContentLengthLong(){return data.length;}
                    public InputStream getInputStream(){ return new ByteArrayInputStream(data); }
                };
            }
        });
        PodcastStore db=PodcastStore.get(RuntimeEnvironment.getApplication());
        Show s=new Show(); s.title="Test"; s.feed="https://203.0.113.4/feed.xml";
        Episode e=new Episode(); e.show=s.title; e.feed=s.feed; e.title="Pilot"; e.url="https://203.0.113.4/pilot.mp3";
        s.episodes.add(e);
        db.wifiOnly(false); db.subscribe(s); db.download(e); db.mark(e,45); db.progress(e,62); db.enqueue(e); drain(db);
        assertEquals(1,db.downloads().size());
        assertArrayEquals(data,java.nio.file.Files.readAllBytes(db.offline(e).toPath()));
        Field f=PodcastStore.class.getDeclaredField("instance");f.setAccessible(true);f.set(null,null);
        PodcastStore restored=PodcastStore.get(RuntimeEnvironment.getApplication());
        drain(restored);
        assertFalse(restored.wifiOnly()); assertEquals("Test",restored.shows().get(0).title);
        assertEquals("Pilot",restored.shows().get(0).episodes.get(0).title);
        assertEquals("Pilot",restored.recent().title);
        assertEquals("Pilot",restored.queue().get(0).title);
        assertEquals(62,restored.position(e)); assertEquals(Arrays.asList(45),restored.marks(e));
        restored.unsubscribe(s.feed); drain(restored);
        assertEquals(1,restored.downloads().size()); assertTrue(restored.shows().isEmpty());
        assertArrayEquals(data,java.nio.file.Files.readAllBytes(restored.offline(e).toPath()));
        restored.deleteDownload(e); assertNull(restored.offline(e)); assertTrue(restored.downloads().isEmpty());
        assertEquals(62,restored.position(e));
    }
}

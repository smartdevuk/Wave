package uk.smartdev.wave;

import android.content.Context;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.MusicCatalog.Page;
import uk.smartdev.wave.Sonos.Room;

/** A generated Plex collection with tracks beyond the end of the speaker index. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class PlexIndexTest {
    private static final String A="9e12c0d45bb85b3b7d809778a7717462";
    private static final String B="95d65fc26c503fc93c3ba28d261cb640";
    private static final Room OFFICE=new Room("RINCON_A","Office","192.168.5.12","RINCON_A");
    private static final Room HALL=new Room("RINCON_B","Hall","192.168.5.77","RINCON_B");

    private static class Source implements LibraryIndex.Reader {
        final int tracks;
        final String prefix;
        final List<String> calls=new CopyOnWriteArrayList<>();
        final CountDownLatch gate=new CountDownLatch(1);
        int pause=-1,fail=-1,missing;
        Source(int tracks,String prefix){this.tracks=tracks;this.prefix=prefix;}
        String uri(int n){return "x-file-cifs://nas/music/"+prefix+"/"+n+".flac";}
        public Page browse(String ip,String id,int offset,int limit)throws IOException{
            boolean track=MusicCatalog.TRACKS.equals(id),album=MusicCatalog.ALBUMS.equals(id);
            calls.add(id+"@"+offset);
            if(track && offset==fail)throw new IOException("Private details must not be displayed");
            if(track && offset==pause){
                try{if(!gate.await(20,TimeUnit.SECONDS))throw new IOException("Timed out");}
                catch(InterruptedException stop){throw new InterruptedIOException();}
            }
            int total=track?tracks:1;
            List<Entry> page=new ArrayList<>();
            for(int i=offset;i<Math.min(offset+limit,total);i++){
                String kind=track?"track":album?"album":"artist";
                String key="plex:"+kind+":"+i;
                String title=track?(i<missing?"Offshare":prefix)+" "+i:album?"In Rainbows":"Radiohead";
                String uri=track?(i<missing?"":uri(i)):(album?key:"");
                page.add(new Entry(key,title,"Radiohead","In Rainbows","plexart:42",uri,kind,
                        !track,168,1,track?"<res>"+uri+"</res>":"","Rock",2007));
            }
            return new Page(page,total,"7");
        }
    }
    private static void await(BooleanSupplier check)throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
        while(!check.getAsBoolean() && System.nanoTime()<end)Thread.sleep(5);
        assertTrue("Waiting for music index",check.getAsBoolean());
    }

    @Test public void switchResumeLargeLibraryAndForget()throws Exception{
        Context app=RuntimeEnvironment.getApplication();
        Source speaker=new Source(41,"Speaker");
        LibraryIndex sonos=new LibraryIndex(app,null,speaker);
        List<String> samples;
        try{
            sonos.start(OFFICE,true);
            await(()->!sonos.state().busy);
            samples=sonos.exampleUris();
            assertEquals(20,samples.size());
            assertTrue(samples.contains(speaker.uri(0)));
            assertTrue(samples.contains(speaker.uri(38)));
        }finally{sonos.close();}
        File legacy=ChartMatch.legacyFile(app);
        try(OutputStream out=new FileOutputStream(legacy)){out.write(4);}
        Source library=new Source(85000,"Plex");
        library.pause=600;library.missing=3;
        LibraryIndex partial=new LibraryIndex(app,null,library,A);
        try{
            partial.start(OFFICE,false);
            await(()->library.calls.contains("A:TRACKS@600"));
            assertEquals(600,partial.state().scanned);
            assertEquals(85000,partial.state().total);
            assertEquals(3,partial.state().unmapped);
            assertEquals("Plex 522",partial.search("plex 522","",1).get(0).title);
            assertEquals(samples,partial.exampleUris());
            partial.start(HALL,false);
            assertEquals(600,partial.state().scanned);
            assertEquals(1,Collections.frequency(library.calls,"A:TRACKS@0"));
        }finally{partial.close();}
        library.gate.countDown();
        library.calls.clear();
        LibraryIndex resumed=new LibraryIndex(app,null,library,A);
        try{
            resumed.start(HALL,false);
            await(()->!resumed.state().busy);
            assertTrue(resumed.state().error,resumed.state().complete);
            assertTrue(library.calls.contains("A:TRACKS@600"));
            assertFalse(library.calls.contains("A:TRACKS@300"));
            assertEquals(85000,resumed.state().scanned);
            assertEquals(3,resumed.state().unmapped);
            assertEquals(1,resumed.state().albums);
            assertEquals(1,resumed.state().artists);
            assertEquals("plex:album:0",resumed.albums().get(0).uri);
            assertTrue(resumed.albums().get(0).playable);
            assertTrue(resumed.search("Offshare",MusicCatalog.TRACKS,10).isEmpty());
            assertEquals(library.uri(84999),resumed.search("Plex 84999","",1).get(0).uri);
            assertEquals("Plex 84999",resumed.trackFor(library.uri(84999)).title);
            assertNull(resumed.trackFor(speaker.uri(1)));
            assertEquals("Plex 84999",resumed.hits(Collections.singletonList(
                    new ChartMatch.Song("Plex 84999","Radiohead")),5).get(0).title);
            assertTrue(legacy.isFile());
        }finally{resumed.close();}

        library.calls.clear();
        LibraryIndex cached=new LibraryIndex(app,null,library,A);
        Source replacement=new Source(8,"Alternate");
        LibraryIndex other=new LibraryIndex(app,null,replacement,B);
        try{
            cached.start(OFFICE,false);
            await(()->!cached.state().busy);
            assertEquals(3,library.calls.size());
            assertEquals(3,cached.state().unmapped);
            assertEquals(85000,cached.state().scanned);
            other.start(OFFICE,false);
            await(()->!other.state().busy);
            assertEquals(8,other.state().scanned);
            assertEquals(0,other.state().unmapped);
            assertNull(other.trackFor(library.uri(11)));
            assertEquals("Alternate 6",other.trackFor(replacement.uri(6)).title);
            LibraryIndex.forgetPlex(app,A);
            assertNotNull(cached.trackFor(library.uri(4)));
        }finally{cached.close();other.close();}
        await(()->!app.getDatabasePath("wave-plex-"+A+".db").exists());
        assertTrue(app.getDatabasePath("wave-plex-"+B+".db").isFile());
        LibraryIndex.forgetPlex(app,B);
        await(()->!app.getDatabasePath("wave-plex-"+B+".db").exists());
        speaker.calls.clear();
        LibraryIndex restored=new LibraryIndex(app,null,speaker);
        try{
            restored.start(OFFICE,false);
            await(()->!restored.state().busy);
            assertEquals(3,speaker.calls.size());
            assertEquals(41,restored.state().scanned);
            assertNotNull(restored.trackFor(speaker.uri(20)));
            assertNull(restored.trackFor(library.uri(20)));
        }finally{restored.close();}
    }

    @Test public void reconnectResumesOnlyMissingPages()throws Exception{
        Source library=new Source(825,"Recover");
        library.fail=600;
        LibraryIndex index=new LibraryIndex(RuntimeEnvironment.getApplication(),null,library,A);
        try{
            index.start(OFFICE,false);
            await(()->!index.state().busy);
            assertEquals(600,index.state().scanned);
            library.calls.clear();
            library.fail=-1;
            index.reconnected(OFFICE);
            await(()->!index.state().busy);
            assertTrue(index.state().complete);
            assertTrue(index.state().error.isEmpty());
            assertTrue(library.calls.contains("A:TRACKS@0"));
            assertFalse(library.calls.contains("A:TRACKS@300"));
            assertTrue(library.calls.contains("A:TRACKS@600"));
            assertNotNull(index.trackFor(library.uri(824)));
        }finally{index.close();}
    }

    @Test public void aboveSpeakerLimitAndMissingFolders()throws Exception{
        Context app=RuntimeEnvironment.getApplication();
        Source library=new Source(120000,"Large");
        library.fail=300;
        LibraryIndex index=new LibraryIndex(app,null,library,A);
        try{
            index.start(OFFICE,false);
            await(()->!index.state().busy);
            assertEquals(120000,index.state().total);
            assertEquals(300,index.state().scanned);
            assertTrue(index.state().error.contains("Plex"));
            assertFalse(index.state().error.contains("Private"));
            assertTrue(index.exampleUris().isEmpty());
        }finally{index.close();}
        Source unmapped=new Source(9,"Missing");
        unmapped.missing=9;
        LibraryIndex blocked=new LibraryIndex(app,null,unmapped,B);
        try{
            blocked.start(OFFICE,false);
            await(()->!blocked.state().busy);
            assertEquals(9,blocked.state().unmapped);
            assertFalse(blocked.state().complete);
            assertTrue(blocked.state().error.contains("No playable Plex tracks"));
            assertTrue(blocked.state().error.contains("shared folders"));
            assertTrue(blocked.search("Offshare",MusicCatalog.TRACKS,10).isEmpty());
        }finally{blocked.close();}
    }
}

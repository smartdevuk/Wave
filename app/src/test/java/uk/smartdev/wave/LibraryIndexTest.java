package uk.smartdev.wave;

import android.content.Context;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import uk.smartdev.wave.MusicCatalog.Entry;
import uk.smartdev.wave.MusicCatalog.Page;
import uk.smartdev.wave.ChartMatch.Song;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class LibraryIndexTest {
    private static final Sonos.Room ROOM=new Sonos.Room("RINCON_A","Office","192.168.5.12","RINCON_A");
    private static final class Speaker implements LibraryIndex.Reader {
        final List<String> calls=new CopyOnWriteArrayList<>();
        volatile String revision="14";
        int pause=-1;
        boolean fail;
        final CountDownLatch gate=new CountDownLatch(1);
        final int count,page;
        Speaker(int count,int page){this.count=count;this.page=page;}
        public Page browse(String ip,String id,int offset,int limit)throws IOException {
            boolean tracks=id.equals(MusicCatalog.TRACKS),albums=id.equals(MusicCatalog.ALBUMS);
            calls.add(id+"@"+offset);
            if(fail)throw new IOException("Offline");
            if(tracks && offset==pause){
                try{if(!gate.await(30,TimeUnit.SECONDS))throw new IOException("Timed out");}
                catch(InterruptedException stopped){throw new InterruptedIOException();}
            }
            int total=tracks?count:2;
            List<Entry> list=new ArrayList<>();
            for(int i=offset;i<Math.min(total,offset+Math.min(page,limit));i++){
                String album=i==0?"Definitely Maybe":"Lemonade";
                String artist=i==0?"Oasis":"Beyoncé";
                String name=tracks?(i==0?"Live Forever":i==1?"Hold Up":"Song "+i):albums?album:artist;
                String uri=tracks?"x-file-cifs://nas/testing/"+i+".flac":"";
                String key=tracks?"S:"+i:id+"/"+i;
                String meta="<DIDL-Lite><item id='"+key+"'><dc:title>"+name+"</dc:title><res>"+uri+"</res></item></DIDL-Lite>";
                list.add(new Entry(key,name,tracks || albums?artist:"",album,"http://"+ip+":1400/getaa?i="+i,uri,
                        tracks?"track":albums?"album":"artist",!tracks,193,i+1,meta,"Pop",1997));
            }
            return new Page(list,total,revision);
        }
    }
    private static void await(BooleanSupplier check)throws Exception {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
        while(!check.getAsBoolean() && System.nanoTime()<until)Thread.sleep(5);
        assertTrue("Waiting for local music index",check.getAsBoolean());
    }
    private static long ms(long start){return (System.nanoTime()-start)/1000000;}
    @Test public void interruptionResumeQueriesAndWarmRoomChange()throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        Speaker s=new Speaker(11,2);s.pause=4;
        LibraryIndex first=new LibraryIndex(c,null,s);
        List<Song> chart=Arrays.asList(new Song("Song 10","Beyonce"),new Song("Live Forever","Oasis"));
        try {
            first.start(ROOM,true);
            await(()->s.calls.contains("A:TRACKS@4"));
            assertEquals(4,first.state().scanned);assertEquals(11,first.state().total);
            assertTrue(first.state().albumsComplete && first.state().artistsComplete);
            assertEquals("Live Forever",first.hits(chart,100).get(0).title);
            assertEquals(1,first.hits(chart,100).size());
            assertEquals("Oasis",first.search("oasi","",10).get(0).title);
            assertEquals("Live Forever",first.search("oas liv",null,10).get(0).title);
            assertEquals("Beyoncé",first.search("beyonce",MusicCatalog.ARTISTS,3).get(0).title);
            assertEquals(2,first.albums().size());
            assertEquals("Lemonade",first.search("Lemon",MusicCatalog.ALBUMS,3).get(0).title);
            assertEquals(5,s.calls.size()); // 3 track pages and one each for artists and albums
        } finally {first.close();}
        s.gate.countDown();s.calls.clear();
        LibraryIndex next=new LibraryIndex(c,null,s);
        try {
            next.start(ROOM,false);
            await(()->!next.state().busy);
            assertTrue(next.state().error,next.state().complete);
            assertTrue(s.calls.contains("A:TRACKS@4"));assertFalse(s.calls.contains("A:TRACKS@2"));
            assertEquals("Song 10",next.hits(chart,100).get(0).title);
            assertEquals(2,next.hits(chart,100).size());
            s.calls.clear();
            next.start(new Sonos.Room("RINCON_B","Hall","192.168.5.77","RINCON_B"),false);
            await(()->!next.state().busy);
            assertEquals(3,s.calls.size());
            assertEquals("http://192.168.5.77:1400/getaa?i=0",next.search("Live Forever","",1).get(0).art);
            s.calls.clear();s.revision="15";
            next.start(ROOM,false);await(()->!next.state().busy);
            assertTrue(s.calls.contains("A:TRACKS@2"));
            assertEquals(11,next.state().scanned);
            s.fail=true;next.start(ROOM,true);
            await(()->!next.state().busy && !next.state().error.isEmpty());
            assertEquals("Song 10",next.hits(chart,100).get(0).title);
            next.start(null,false);
            assertTrue(next.search("oasis","",5).isEmpty());
        } finally {next.close();}
    }

    @Test public void largeLibrary()throws Exception {
        Context c=RuntimeEnvironment.getApplication();
        Speaker s=new Speaker(50000,100);
        LibraryIndex index=new LibraryIndex(c,null,s);
        long start=System.nanoTime();
        try{
            index.start(ROOM,true);
            await(()->!index.state().busy);
            assertTrue(index.state().error,index.state().complete);
            assertEquals(50000,index.state().scanned);
            assertEquals(502,s.calls.size());
            System.out.println("50,000 generated tracks, initial load "+ms(start)+" ms");
        } finally { index.close(); }
        s.calls.clear();
        LibraryIndex warm=new LibraryIndex(c,null,s);
        try {
            start=System.nanoTime();
            warm.start(ROOM,false);await(()->!warm.state().busy);
            assertEquals(3,s.calls.size());
            System.out.println("Warm open + three validation pages "+ms(start)+" ms");
            start=System.nanoTime();
            List<Entry> rows=warm.search("song 49999","",20);
            assertEquals("Song 49999",rows.get(0).title);
            assertTrue(rows.get(0).meta.contains("Song 49999"));
            System.out.println("Mixed artist, album and title search "+ms(start)+" ms");
            List<Song> chart=Arrays.asList(new Song("Song 49999","Beyoncé"),new Song("Live Forever","Oasis"));
            start=System.nanoTime();
            assertEquals(2,warm.hits(chart,100).size());
            System.out.println("First chart query "+ms(start)+" ms");
            start=System.nanoTime();
            assertEquals("Song 49999",warm.hits(chart,100).get(0).title);
            System.out.println("Repeated chart query "+ms(start)+" ms");
            assertEquals(3,s.calls.size());
        } finally {warm.close();}
    }
}

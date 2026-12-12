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
            assertEquals("http://192.168.5.77:1400/getaa?i=0",next.artFor("Oasis","Definitely Maybe").get(0));
            assertEquals("http://192.168.5.77:1400/getaa?i=0",next.trackFor("x-file-cifs://nas/testing/0.flac").art);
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

    private static Entry cover(String kind,String artist,String album,String file,String image){
        boolean folder=kind.equals("album");
        String uri=folder?"":"x-file-cifs://music/album/"+file;
        String art=image.isEmpty()?"":"http://"+ROOM.ip+":1400/getaa?file="+image;
        return new Entry(file,folder?album:file,artist,folder?"":album,art,uri,kind,folder,200,2);
    }
    @Test public void recoverAlbumArtAndQueueMetadata()throws Exception{
        Context c=RuntimeEnvironment.getApplication();
        List<Entry> tracks=Arrays.asList(
                cover("track","The Group","Gold","bare",""),
                cover("track","Another","Gold","other","other.jpg"),
                cover("track","The Group","Gold (Remastered)","edition","remaster.jpg"),
                cover("track","The Group","Gold","one","cover.jpg"),
                cover("track","The Group","Gold","two","two.jpg"),
                cover("track","The Group","Gold","three","three.jpg"),
                cover("track","The Group","Gold","four","four.jpg"),
                cover("track","Various Artists","Gold","mix","mix.jpg"),
                cover("track","Various Artists","Gold","empty",""));
        List<Entry> albums=Arrays.asList(
                cover("album","The Group","Gold","a","cover.jpg"),
                cover("album","Various Artists","Gold","b","ambiguous.jpg"));
        List<String> calls=new CopyOnWriteArrayList<>();
        LibraryIndex.Reader source=(ip,id,offset,limit)->{
            calls.add(id);
            List<Entry> rows=MusicCatalog.ALBUMS.equals(id)?albums:
                    MusicCatalog.TRACKS.equals(id)?tracks:Collections.emptyList();
            return new Page(rows,rows.size(),"7");
        };
        LibraryIndex index=new LibraryIndex(c,null,source);
        try{
            index.start(ROOM,true);await(()->!index.state().busy);
            assertTrue(index.state().error,index.state().complete);
            String base="http://"+ROOM.ip+":1400/getaa?file=";
            List<String> expected=Arrays.asList(base+"cover.jpg",base+"two.jpg",base+"three.jpg");
            assertEquals(expected,index.artFor("the group"," Gold "));
            assertEquals(expected,index.artFor(null,null,index.trackFor(tracks.get(0).uri)));
            assertEquals(expected,index.artFor("The Group","Gold",index.trackFor(tracks.get(4).uri)));
            assertEquals(base+"four.jpg",index.artFor(null,null,index.trackFor(tracks.get(6).uri)).get(1));
            assertEquals(Collections.singletonList(base+"remaster.jpg"),index.artFor("The Group","Gold (Remastered)"));
            assertEquals(Collections.singletonList(base+"other.jpg"),index.artFor("Another","Gold"));
            assertTrue(index.artFor("The Group","Gold (Deluxe)").isEmpty());
            assertTrue(index.artFor(null,"Gold").isEmpty());assertTrue(index.artFor("Unknown","Gold").isEmpty());
            assertTrue(index.artFor("Various Artists","Gold").isEmpty());
            assertEquals(Collections.singletonList(base+"mix.jpg"),index.artFor(null,null,index.trackFor(tracks.get(7).uri)));
            assertTrue(index.artFor(null,null,index.trackFor(tracks.get(8).uri)).isEmpty());
            Entry found=index.trackFor(tracks.get(0).uri);
            assertEquals("Gold",found.album);assertEquals("The Group",found.artist);
            assertNull(index.trackFor(null));assertNull(index.trackFor("x-file-cifs://music/album/%"));
            assertEquals(3,calls.size());
        }finally{index.close();}
        // Recreate the 2.3 layout, then upgrade without rescanning the library.
        try(android.database.sqlite.SQLiteDatabase db=c.openOrCreateDatabase("wave-library-index.db",Context.MODE_PRIVATE,null)){
            for(String name:new String[]{"track_link","track_covers","album_covers"})db.execSQL("DROP INDEX "+name);
            db.setVersion(1);
        }
        LibraryIndex upgrade=new LibraryIndex(c,null,(ip,id,start,limit)->{throw new IOException("Offline");});
        try{
            upgrade.start(ROOM,false);await(()->!upgrade.state().busy);
            assertTrue(upgrade.state().complete);
            assertEquals(3,upgrade.artFor("The Group","Gold").size());
            assertEquals("Gold",upgrade.trackFor(tracks.get(0).uri).album);
            upgrade.start(null,false);
            assertTrue(upgrade.artFor("The Group","Gold").isEmpty());
            assertNull(upgrade.trackFor(tracks.get(0).uri));
        }finally{upgrade.close();}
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
            start=System.nanoTime();
            assertEquals("Song 49999",warm.trackFor("x-file-cifs://nas/testing/49999.flac").title);
            assertEquals(3,warm.artFor("Beyoncé","Lemonade").size());
            assertTrue(warm.artFor("Beyoncé","Unknown Edition").isEmpty());
            System.out.println("Queue metadata and two cover queries "+ms(start)+" ms");
            assertEquals(3,s.calls.size());
        } finally {warm.close();}
    }
}

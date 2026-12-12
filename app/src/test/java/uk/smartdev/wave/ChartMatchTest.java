package uk.smartdev.wave;

import android.content.Context;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import uk.smartdev.wave.ChartMatch.Song;
import uk.smartdev.wave.MusicCatalog.Entry;

/** Mock speaker with deliberately short pages. No query contains a song or artist. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class ChartMatchTest {
    private final List<String[]> rows=new ArrayList<>();
    private final List<Integer> offsets=new ArrayList<>();
    private String revision="7";
    private int page=2;
    private boolean changeCount=false;

    private void add(String title,String artist) { rows.add(new String[]{title,artist}); }

    private String page(int offset) {
        int end=Math.min(rows.size(),offset+page);
        StringBuilder xml=new StringBuilder("<DIDL-Lite xmlns:dc='urn:dc' xmlns:upnp='urn:upnp'>");
        for(int i=offset;i<end;i++) {
            String[] r=rows.get(i);
            xml.append("<item id='S://x/").append(i).append("'><dc:title>").append(Sonos.escaped(r[0]))
               .append("</dc:title><dc:creator>").append(Sonos.escaped(r[1]))
               .append("</dc:creator><upnp:album>Album</upnp:album><dc:date>1995-06-12</dc:date>")
               .append("<upnp:genre>Rock</upnp:genre><upnp:albumArtURI>/getaa?x=").append(i)
               .append("</upnp:albumArtURI><upnp:class>object.item.audioItem.musicTrack</upnp:class>")
               .append("<res duration='0:03:07'>x-file-cifs://x/").append(i).append(".flac</res></item>");
        }
        xml.append("</DIDL-Lite>");
        return "<u:BrowseResponse xmlns:u='urn:response'><NumberReturned>"+(end-offset)+"</NumberReturned>"
            +"<TotalMatches>"+(rows.size()+(changeCount && offset>0?1:0))+"</TotalMatches>"
            +"<UpdateID>"+revision+"</UpdateID><Result>"+Sonos.escaped(xml.toString())+"</Result></u:BrowseResponse>";
    }

    private void install() {
        URL.setURLStreamHandlerFactory(protocol -> !"http".equals(protocol)?null:new URLStreamHandler() {
            public URLConnection openConnection(URL u) { throw new AssertionError("No external access"); }
            public URLConnection openConnection(URL u,Proxy p) {
                assertEquals(Proxy.NO_PROXY,p);
                assertEquals("192.168.73.10",u.getHost());
                assertEquals(1400,u.getPort());
                assertEquals("/MediaServer/ContentDirectory/Control",u.getPath());
                return new HttpURLConnection(u) {
                    final ByteArrayOutputStream out=new ByteArrayOutputStream();
                    public void connect() {}
                    public boolean usingProxy() {return false;}
                    public void disconnect() {}
                    public OutputStream getOutputStream() {return out;}
                    public int getResponseCode() {return 200;}
                    public InputStream getInputStream() throws IOException {
                        org.w3c.dom.Element action=Sonos.parse(out.toString("UTF-8")).getDocumentElement();
                        assertEquals("A:TRACKS",Sonos.field(action,"ObjectID"));
                        assertEquals("BrowseDirectChildren",Sonos.field(action,"BrowseFlag"));
                        int at=Integer.parseInt(Sonos.field(action,"StartingIndex"));
                        offsets.add(at);
                        return new ByteArrayInputStream(page(at).getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
    }

    @Test public void orderedCachedAndCancellable() throws Exception {
        install();
        Context c=RuntimeEnvironment.getApplication();
        Sonos.Room room=new Sonos.Room("RINCON_A","Study","192.168.73.10","RINCON_A");
        add("Hero (Live)","Bob");
        add("Hero","A different artist");
        add("Live Forever (Remastered 2014)","Oasis");
        add("Don't Look Back in Anger","Oasis");
        add("London Calling","Clash, The");
        add("Crazy in Love (feat. JAY-Z)","Beyoncé");
        add("Live Forever","Oasis");
        add("Pictures (feat. Guest) (Karaoke)","Singer");
        add("Proud Mary","Ike & Tina Turner");
        List<Song> chart=Arrays.asList(new Song("London Calling - 2009 Remaster","The Clash"),
                new Song("Hero","Bob"),new Song("Crazy In Love","Beyonce featuring Jay-Z"),
                new Song("Pictures","Singer"),new Song("Live Forever","Oasis"),
                new Song("Live Forever (Radio Edit)","Oasis"),new Song("Don’t Look Back in Anger","Oasis"),
                new Song("Proud Mary","Ike and Tina Turner"));
        List<Integer> seen=new ArrayList<>();
        List<Entry> list=ChartMatch.find(c,room,chart,11,false,(n,total,count)->{
            if(total>0)seen.add(n); return true;
        });
        assertEquals(Arrays.asList(0,2,4,6,8),offsets);
        assertEquals(9,(int)seen.get(seen.size()-1));
        assertEquals(5,list.size());
        assertEquals("London Calling",list.get(0).title);
        assertEquals("Beyoncé",list.get(1).artist);
        assertEquals("Live Forever",list.get(2).title);
        assertEquals("Don't Look Back in Anger",list.get(3).title);
        assertEquals("Proud Mary",list.get(4).title);

        List<Song> alt=new ArrayList<>(chart); Collections.reverse(alt);
        offsets.clear();
        List<Entry> cached=ChartMatch.find(c,room,alt,1,false,null);
        assertEquals(Collections.singletonList(0),offsets);
        assertEquals(1,cached.size());
        Entry e=cached.get(0);
        assertEquals("Proud Mary",e.title);
        assertEquals("Rock",e.genre);assertEquals(1995,e.year);assertEquals(187,e.duration);
        assertEquals(list.get(4).meta,e.meta);
        assertEquals(list.get(4).art,e.art);
        assertEquals(list.get(4).uri,e.uri);

        offsets.clear();
        try {
            ChartMatch.find(c,room,chart,8,true,(n,total,count)->n<4);
            fail("Cancelled refresh must not return partial results");
        } catch(InterruptedIOException expected) {}
        assertEquals(Arrays.asList(0,2),offsets);
        offsets.clear();
        assertEquals(5,ChartMatch.find(c,room,chart,8,false,null).size());
        assertEquals(Collections.singletonList(0),offsets);

        // A fresh index with the same count can still change the last page.
        offsets.clear(); revision="8"; rows.get(8)[0]="Other recording";
        assertEquals(4,ChartMatch.find(c,room,chart,8,false,null).size());
        assertEquals(5,offsets.size());

        offsets.clear(); rows.get(0)[0]="Hero";
        assertEquals(5,ChartMatch.find(c,room,chart,8,false,null).size());
        assertEquals(5,offsets.size());

        offsets.clear(); add("New single","Artist");
        assertEquals(5,ChartMatch.find(c,room,chart,8,false,null).size());
        assertEquals(5,offsets.size());

        changeCount=true;
        try {
            ChartMatch.find(c,room,chart,8,true,null);fail("Count changed during scan");
        } catch(IOException expected) {assertTrue(expected.getMessage().contains("index changed"));}
        changeCount=false;
        // Reopen a damaged cache without returning stale rows.
        try(FileOutputStream damaged=new FileOutputStream(new File(c.getCacheDir(),"wave-track-map.gz"))) {
            damaged.write(new byte[]{0,1,2});
        }
        offsets.clear(); ChartMatch.find(c,room,chart,8,false,null);
        assertEquals(5,offsets.size());

        // Verify caching across large numbers of unmatched entries and limits.
        page=100;
        for(int i=0;i<202;i++)add("Sample "+i,"Other artist");
        add("Here I Am","Singer");
        List<Song> latest=Collections.singletonList(new Song("Here I Am (Edited Version)","Singer"));
        offsets.clear();assertEquals(1,ChartMatch.find(c,room,latest,100,false,null).size());
        assertEquals(Arrays.asList(0,100,200),offsets);
        offsets.clear();assertEquals(1,ChartMatch.find(c,room,latest,100,false,null).size());
        assertEquals(Collections.singletonList(0),offsets);
        assertEquals(0,c.getCacheDir().listFiles((dir,name)->name.startsWith("wave-chart-")).length);

        // An upgrade from 2.2 reuses the verified old catalogue after just
        // one live track page. Corrupt files never seed the new database.
        LibraryIndex.Reader speaker=(ip,id,start,limit)->MusicCatalog.TRACKS.equals(id)?
                MusicCatalog.browse(ip,id,start,limit):new MusicCatalog.Page(Collections.emptyList(),0);
        for(boolean corrupt:new boolean[]{true,false}){
            if(corrupt){
                try(RandomAccessFile file=new RandomAccessFile(ChartMatch.legacyFile(c),"rw")){
                    file.setLength(file.length()-7);
                }
            }else{
                revision="9";
                ChartMatch.find(c,room,latest,100,true,null);
            }
            offsets.clear();
            LibraryIndex index=new LibraryIndex(c,null,speaker);
            try{
                index.start(room,false);
                long end=System.nanoTime()+10000000000L;
                while(index.state().busy && System.nanoTime()<end)Thread.sleep(10);
                assertTrue(index.state().error,index.state().complete);
                assertEquals(corrupt?Arrays.asList(0,100,200):Collections.singletonList(0),offsets);
                assertEquals(rows.size(),index.state().scanned);
                assertEquals("Here I Am",index.hits(latest,100).get(0).title);
                assertEquals("Here I Am",index.search("singer here","",2).get(0).title);
                assertFalse(ChartMatch.legacyFile(c).exists());
            }finally {index.close();}
        }
    }
}

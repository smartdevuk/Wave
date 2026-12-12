package uk.smartdev.wave;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.w3c.dom.Element;
import uk.smartdev.wave.MusicCatalog.Entry;
import static uk.smartdev.wave.Sonos.*;

/** Real SOAP envelopes over a scripted transport. No actual speaker is contacted. */
public final class QuickMixTest {
    private static final String IP="192.168.22.14", ID="RINCON_1234567";
    private static final Room room=new Room(ID,"Living room",IP,ID);
    private static final Map<String,List<String>> catalog=new HashMap<>();
    private static final List<String> requests=new ArrayList<>();
    private static final Set<String> rejected=new HashSet<>();
    private static int limit=64, n=0;
    private static void require(boolean condition,String message) {
        if(!condition)throw new AssertionError(message);
    }
    private static String track(int id,String title,String artist,String genre) {
        return "<item id='S:"+id+"'><dc:title>"+escaped(title)+"</dc:title>"
                +"<dc:creator>"+escaped(artist)+"</dc:creator><upnp:genre>"+genre+"</upnp:genre>"
                +"<res>x-file-cifs://test/"+id+".mp3</res>"
                +"<upnp:class>object.item.audioItem.musicTrack</upnp:class></item>";
    }
    private static String folder(String id,String title,String kind) {
        return "<container id='"+id+"'><dc:title>"+title+"</dc:title>"
                +"<upnp:class>object.container."+kind+"</upnp:class></container>";
    }
    private static void put(String id,String... contents) {catalog.put(id,Arrays.asList(contents));}
    private static void reset() {catalog.clear();requests.clear();limit=64;rejected.clear();}
    private static final class Stub extends HttpURLConnection {
        final ByteArrayOutputStream out=new ByteArrayOutputStream();
        String xml;
        Stub(URL url){super(url);}
        public void connect() {}
        public boolean usingProxy(){return false;}
        public void disconnect(){}
        public OutputStream getOutputStream(){return out;}
        public int getResponseCode() throws IOException {
            require(url.getPath().equals("/MediaServer/ContentDirectory/Control"),"Only use local index");
            require(getRequestProperty("SOAPAction").endsWith("#Browse\""),"No queue writes");
            Element body=parse(out.toString("UTF-8")).getDocumentElement();
            String id=field(body,"ObjectID");
            int offset=Integer.parseInt(field(body,"StartingIndex"));
            int count=Integer.parseInt(field(body,"RequestedCount"));
            requests.add(id+"@"+offset);n++;
            require(requests.size()<=26,"Exceeded request budget");
            if(rejected.contains(id))return 500;
            List<String> rows=catalog.getOrDefault(id,Collections.emptyList());
            StringBuilder value=new StringBuilder("<DIDL-Lite xmlns='urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/' "
                    +"xmlns:dc='http://purl.org/dc/elements/1.1/' xmlns:upnp='urn:schemas-upnp-org:metadata-1-0/upnp/'>");
            int returned=Math.min(Math.min(limit,count),Math.max(0,rows.size()-offset));
            for(int i=0;i<returned;i++)value.append(rows.get(offset+i));
            value.append("</DIDL-Lite>");
            xml="<u:BrowseResponse xmlns:u='urn:response'><NumberReturned>"+returned+"</NumberReturned>"
                    +"<TotalMatches>"+rows.size()+"</TotalMatches><Result>"+escaped(value.toString())
                    +"</Result></u:BrowseResponse>";
            return 200;
        }
        public InputStream getInputStream(){return new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8));}
        public InputStream getErrorStream(){
            return new ByteArrayInputStream("<Fault><errorCode>501</errorCode></Fault>".getBytes(StandardCharsets.UTF_8));
        }
    }
    private static Set<String> check(String mix,int size) throws IOException {
        requests.clear();
        List<Entry> tracks=QuickMix.build(room,mix,24);
        require(tracks.size()==size,mix+" expected "+size+", got "+tracks.size()+"; "+requests);
        Set<String> ids=new HashSet<>();
        for(Entry e:tracks) {
            require(e.playable && !e.folder,"Unplayable result");
            require(ids.add(e.id),"Duplicate file");
        }
        return ids;
    }
    private static void alternateLibrary() throws IOException {
        reset();
        List<String> seen=new ArrayList<>();
        List<Entry> songs=QuickMix.build(room,"Rock",2,(ip,id,query,offset,size)->{
            require(IP.equals(ip) && query.isEmpty() && offset==0,"Wrong query");
            seen.add(id);
            List<Entry> entries=new ArrayList<>();
            if(id.equals(MusicCatalog.GENRES))
                entries.add(new Entry("plex:genre:5","Rock","","","","","genre",true,0,0));
            else if(id.equals("plex:genre:5"))
                entries.add(new Entry("plex:album:6","Title","Test","","","plex:album:6","album",true,0,0));
            else if(id.equals("plex:album:6"))
                for(int i=0;i<2;i++)entries.add(new Entry("plex:track:"+i,"Song "+i,"Test","Title","",
                        "x-file-cifs://nas/Music/"+i+".flac","track",false,200,i));
            return new MusicCatalog.Page(entries,entries.size());
        });
        require(songs.size()==2 && requests.isEmpty() &&
                seen.equals(Arrays.asList(MusicCatalog.GENRES,"plex:genre:5","plex:album:6")),
                "Mix changed source during drilldown");
        Set<Integer> offsets=new HashSet<>();
        songs=QuickMix.build(room,"All songs",24,(ip,id,query,offset,size)->{
            require(id.equals(MusicCatalog.TRACKS),"Wrong sampling category");
            offsets.add(offset);
            List<Entry> entries=new ArrayList<>();
            for(int i=offset;i<Math.min(offset+size,85000);i++)
                entries.add(new Entry("plex:track:"+i,"Song "+i,"Test","","","x-file-cifs://nas/Music/"+i+".mp3",
                        "track",false,180,i));
            return new MusicCatalog.Page(entries,85000);
        });
        require(requests.isEmpty() && songs.size()==24 && Collections.max(offsets)>65000 && offsets.size()<=7,
                "Mix should sample the full 85k catalogue with bounded calls");
    }
    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(protocol->!"http".equals(protocol)?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL u){throw new AssertionError("Unexpected request");}
            protected URLConnection openConnection(URL u,Proxy p){
                require(p==Proxy.NO_PROXY && IP.equals(u.getHost()) && u.getPort()==1400,"Wrong host");
                return new Stub(u);
            }
        });
        for(int month=1;month<=12;month++){
            List<String> names=QuickMix.names(month);
            require(names.containsAll(Arrays.asList("Indie","Rock","Pop","UK indie","Classical","All songs")),"Missing mix");
            require(names.contains("Summer")== (month>=6 && month<=8),"Summer "+month);
            require(names.contains("Christmas")== (month==12),"Christmas "+month);
        }
        String rock="A:GENRE/Classic%20Rock",pop="A:GENRE/Pop";
        put("A:GENRE",folder(rock,"Classic Rock","genre.musicGenre"),folder(pop,"Pop","genre.musicGenre"));
        // A capped response, duplicate URIs, a duplicate recording indexed twice and a folder.
        String riff=track(1,"Riff","First",""), ballad=track(3,"Ballad","Second","");
        limit=4;
        put(rock+"//",riff,riff,track(2,"Riff","First",""),ballad,folder("bad","Other","album.musicAlbum"));
        put(pop+"//",track(4,"Pop song","Someone",""));
        require(check("Rock",2).equals(new HashSet<>(Arrays.asList("S:1","S:3"))),"Wrong songs for Rock");
        require(check("Pop",1).contains("S:4"),"Incorrect genre");
        reset();
        // An older speaker rejects the all-artists shortcut. Use its returned IDs as-is.
        put("A:GENRE",folder("A:GENRE/Rock","Rock","genre.musicGenre"));
        rejected.add("A:GENRE/Rock//");
        put("A:GENRE/Rock",folder("artist.23","Artist 23","person.musicArtist"));
        put("artist.23",folder("album.37","Album 37","album.musicAlbum"));
        put("album.37",riff,ballad);
        require(check("Rock",2).contains("S:3"),"Drilldown");
        reset();
        put("A:GENRE",folder("A:GENRE/Indie","Indie","genre.musicGenre"));
        put("A:GENRE/Indie//",track(7,"One","American Band","Indie"));
        put("A:GENRE/Indie",folder("A:GENRE/Indie/Wet%20Leg","Wet Leg","person.musicArtist"),
                folder("some-band","American Band","person.musicArtist"));
        put("A:GENRE/Indie/Wet%20Leg/",track(16,"Title","Wet Leg",""));
        put("A:ARTIST",folder("A:ARTIST/The%20Smiths","The Smiths","person.musicArtist"));
        put("A:ARTIST/The%20Smiths/",track(8,"Song","The Smiths",""));
        put("A:TRACKS",track(7,"One","American Band","Indie"),
                track(9,"Two","Blur","Rock"),track(10,"Three","Another group","British Indie"),
                track(11,"Concerto","Artist","Baroque"),track(12,"Blur","Band","Indie"));
        require(check("UK indie",4).equals(new HashSet<>(Arrays.asList("S:8","S:9","S:10","S:16"))),"UK tags or bands");
        rejected.add("A:GENRE:Classical");
        require(check("Classical",1).contains("S:11"),"Classical tags");
        reset();
        put("A:TRACKS:Christmas",track(21,"Christmas Day","Artist","Pop"),track(26,"Unrelated title","Band","Rock"));
        put("A:TRACKS:xmas",track(22,"Happy Xmas","Artist",""));
        put("A:ALBUM:Christmas",folder("holiday","Christmas classics","album.musicAlbum"));
        put("holiday",track(23,"Carols","Choir",""));
        put("A:TRACKS:Summer",track(31,"Summertime","Artist",""));
        put("A:TRACKS:sunshine",track(32,"Sunshine","Artist",""));
        require(check("Christmas",3).contains("S:23"),"Seasonal album");
        require(check("Summer",2).contains("S:31"),"Summer keywords");
        require(check("Indie",0).isEmpty(),"Don't substitute unrelated songs");
        reset();
        List<String> longList=new ArrayList<>();
        for(int i=0;i<20000;i++)longList.add(track(i,"Song "+i,"Act "+(i%12),""));
        catalog.put("A:TRACKS",longList);
        limit=29;
        List<Entry> sample=QuickMix.build(room,"All songs",24);
        require(sample.size()==24 && requests.size()<=7,"Large library should be sampled");
        Set<String> artists=new HashSet<>();
        boolean deep=false;
        for(int i=0;i<sample.size();i++){
            if(i<12)artists.add(sample.get(i).artist);
            if(Integer.parseInt(sample.get(i).id.substring(2))>5000)deep=true;
            if(i>0)require(!sample.get(i-1).artist.equals(sample.get(i).artist),"Repeated consecutive artist");
        }
        require(artists.size()==12 && deep,"Only sampled first page or failed artist rotation");
        alternateLibrary();
        Thread.currentThread().interrupt();
        try {QuickMix.build(room,"Rock",24);throw new AssertionError("Expected cancellation");}
        catch(InterruptedIOException cancelled){require(Thread.interrupted(),"Interrupted flag");}
        System.out.println("Quick Play passed "+n+" library requests, season boundaries, artist rotation and cancellation.");
    }
}

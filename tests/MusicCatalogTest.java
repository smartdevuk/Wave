package uk.smartdev.wave;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Queue;
import org.w3c.dom.Element;

import static uk.smartdev.wave.MusicCatalog.*;
import static uk.smartdev.wave.Sonos.*;

/** Scripted ContentDirectory responses and real SOAP serialization, without a speaker. */
public final class MusicCatalogTest {
    private static final String IP="192.168.14.2", ID="RINCON_00000000000201400";
    private static final Room ROOM=new Room(ID,"Study",IP,ID);
    private static final String OPEN="<DIDL-Lite xmlns='urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/' "
            +"xmlns:upnp='urn:schemas-upnp-org:metadata-1-0/upnp/' xmlns:dc='http://purl.org/dc/elements/1.1/' "
            +"xmlns:r='urn:schemas-rinconnetworks-com:metadata-1-0/'>";
    private static final Queue<Step> pending=new ArrayDeque<>();
    private static int calls;

    private static final class Step {
        final String action, response;
        final String[] values;
        Step(String action,String response,String[] values) {
            this.action=action; this.response=response; this.values=values;
        }
    }
    private static void expect(String action,String result,String... args) {
        pending.add(new Step(action,result,args));
    }
    private static void require(boolean b,String why) { if (!b) throw new AssertionError(why); }
    private interface Operation { void run() throws IOException; }
    private static void reject(Operation op) {
        try { op.run(); throw new AssertionError("Should have rejected request"); }
        catch (IOException expected) {}
    }

    private static class Fixture extends HttpURLConnection {
        final ByteArrayOutputStream request=new ByteArrayOutputStream();
        final Step step=pending.remove();
        Fixture(URL url) { super(url); }
        public void connect() {}
        public boolean usingProxy() { return false; }
        public void disconnect() {}
        public OutputStream getOutputStream() { return request; }
        public int getResponseCode() throws IOException {
            calls++;
            String path=step.action.equals("Browse")?"/MediaServer/ContentDirectory/Control":
                    step.action.equals("GetZoneGroupState")?"/ZoneGroupTopology/Control":
                            "/MediaRenderer/AVTransport/Control";
            require(path.equals(url.getPath()),"Expected "+step.action+" on "+path);
            require(getRequestProperty("SOAPAction").endsWith("#"+step.action+"\""),"Expected "+step.action);
            Element body=parse(request.toString("UTF-8")).getDocumentElement();
            for (int i=0;i<step.values.length;i+=2) {
                String key=step.values[i], expected=step.values[i+1];
                String found;
                if (key.startsWith("didl.")) {
                    Element meta=parse(field(body,"EnqueuedURIMetaData")).getDocumentElement();
                    found=field(meta,key.substring(5));
                } else found=field(body,key);
                require(expected.equals(found),key+" expected "+expected+", got "+found);
            }
            return step.response.startsWith("ERR")?500:200;
        }
        private static InputStream stream(String xml) {
            return new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8));
        }
        public InputStream getInputStream() {
            return stream("<u:"+step.action+"Response xmlns:u='urn:response'>"+step.response
                    +"</u:"+step.action+"Response>");
        }
        public InputStream getErrorStream() {
            return stream("<Fault><errorCode>"+step.response.substring(3)+"</errorCode></Fault>");
        }
    }

    private static String page(String body,int returned,int total) {
        return "<NumberReturned>"+returned+"</NumberReturned><TotalMatches>"+total+"</TotalMatches>"
                +"<Result>"+escaped(OPEN+body+"</DIDL-Lite>")+"</Result>";
    }
    private static void next(String id,int offset,int limit,String body,int count,int total) {
        expect("Browse",page(body,count,total),"ObjectID",id,"BrowseFlag","BrowseDirectChildren",
                "StartingIndex",""+offset,"RequestedCount",""+limit,"Filter","*","SortCriteria","");
    }
    private static void topology(String coordinator) {
        String xml="<ZoneGroups><ZoneGroup Coordinator='"+coordinator+"'><ZoneGroupMember UUID='"+ID
                +"' Location='http://"+IP+":1400/xml/device_description.xml' ZoneName='Study'/>"
                +"</ZoneGroup></ZoneGroups>";
        expect("GetZoneGroupState","<ZoneGroupState>"+escaped(xml)+"</ZoneGroupState>");
    }
    private static void add(String uri,String title,String service,int amount) {
        expect("AddURIToQueue","<FirstTrackNumberEnqueued>8</FirstTrackNumberEnqueued>"
                +"<NumTracksAdded>"+amount+"</NumTracksAdded>","EnqueuedURI",uri,"didl.title",title,
                "didl.desc",service,"didl.res",uri,"DesiredFirstTrackNumberEnqueued","0","EnqueueAsNext","0");
    }
    private static void playAt(int index) {
        expect("SetAVTransportURI","","CurrentURI","x-rincon-queue:"+ID+"#0");
        expect("Seek","","Unit","TRACK_NR","Target",""+index);
        expect("Play","","Speed","1");
    }

    private static void exercise() throws IOException {
        String artistId="A:ARTIST/Bring%20Me%20Home";
        next("A:ARTIST:Caf%C3%A9%20%26%20A%2FB%20%2B%20%23",0,30,
                "<item id='"+artistId+"'><dc:title>Bring Me Home</dc:title>"
                +"<upnp:class>object.container.person.musicArtist</upnp:class>"
                +"<res>x-rincon-playlist:"+ID+"#"+artistId+"</res></item>",1,1);
        Entry artist=search(IP,ARTISTS,"Café & A/B + #",0,30).items.get(0);
        require(artist.folder && "artist".equals(artist.kind) && !artist.playable,"Artist container");
        reject(()->play(ROOM,artist,false));

        String albumId=artistId+"/Ship%20%26%20Sea";
        String albumUri="x-rincon-playlist:RINCON_OLD#"+albumId;
        String currentUri="x-rincon-playlist:"+ID+"#"+albumId;
        String albumBody="<container id='"+albumId+"' parentID='"+artistId+"'>"
                +"<dc:title>Ship &amp; Sea</dc:title><dc:creator>Bring Me Home</dc:creator>"
                +"<upnp:class>object.container.album.musicAlbum.compilation</upnp:class>"
                +"<res protocolInfo='x-rincon-playlist:*:*:*'>"+albumUri+"</res>"
                +"<upnp:albumArtURI>/getaa?u=A%2520B&amp;v=2</upnp:albumArtURI></container>";
        next(artistId,120,24,albumBody,1,905);
        Page p=browse(IP,artist.id,120,24);
        require(p.total==905 && p.items.size()==1,"Speaker may cap a page below requested size");
        Entry album=p.items.get(0);
        require(album.folder && album.playable && "album".equals(album.kind),"Album");
        require(album.art.equals("http://"+IP+":1400/getaa?u=A%2520B&v=2"),"Absolute art and preserved escapes");
        require(album.title.equals("Ship & Sea") && album.artist.equals("Bring Me Home"),"Album metadata");
        expect("Browse",page(albumBody,1,1),"ObjectID",albumId,"BrowseFlag","BrowseMetadata");
        require(metadata(IP,albumId).uri.equals(albumUri),"Load a recent album by its original id");

        String trackUri="x-file-cifs://music/North%20Sea.flac";
        next(albumId,0,24,"<item id='S://music/North%20Sea.flac'><dc:title>North Sea</dc:title>"
                +"<upnp:artist>Bring Me Home</upnp:artist><upnp:album>Ship &amp; Sea</upnp:album>"
                +"<upnp:class>object.item.audioItem.musicTrack</upnp:class>"
                +"<res duration='0:04:01.90' protocolInfo='x-file-cifs:*:audio/flac:*'>"+trackUri+"</res>"
                +"<upnp:originalTrackNumber>3</upnp:originalTrackNumber></item>",1,1);
        Entry track=browse(IP,album.id,0,24).items.get(0);
        require(!track.folder && track.playable && "track".equals(track.kind) && track.duration==241
                && track.album.equals(album.title) && track.track==3 && track.artist.equals(album.artist),"Track tags");

        next("A:GENRE",0,12,"<item id='A:GENRE/Jazz'><upnp:class>object.container.genre.musicGenre</upnp:class>"
                +"<dc:title>Jazz</dc:title></item>",1,1);
        require("genre".equals(browse(IP,GENRES,0,12).items.get(0).kind),"Genre in item tag");
        String importedId="S://music/list.m3u";
        next("A:PLAYLISTS",0,12,"<container id='"+importedId+"' parentID='A:PLAYLISTS'>"
                +"<dc:title>List</dc:title><upnp:class>object.container.playlistContainer</upnp:class>"
                +"<res>x-file-cifs://music/list.m3u</res></container>",1,1);
        Entry imported=browse(IP,PLAYLISTS,0,12).items.get(0);
        require(imported.playable && "playlist".equals(imported.kind),"Imported playlist");
        next(importedId,0,12,"",0,0);
        require(browse(IP,imported.id,0,12).items.isEmpty(),"Empty playlist");
        String listUri="file:///jffs/settings/savedqueues.rsq#4";
        next("SQ:",0,24,"<item id='SQ:4' parentID='SQ:'><dc:title>Saved</dc:title>"
                +"<upnp:class>object.container.playlistContainer</upnp:class>"
                +"<res>"+listUri+"</res><desc id='cdudn'>SAMPLE</desc></item>",1,1);
        Entry saved=browse(IP,SAVED,0,24).items.get(0);
        require(saved.playable && saved.folder,"Saved playlist");

        topology(ID); add(currentUri,album.title,"RINCON_AssociatedZPUDN",7); playAt(10);
        play(ROOM,album,3);
        topology(ID); add(trackUri,track.title,"RINCON_AssociatedZPUDN",1); playAt(8);
        play(ROOM,track,false);
        topology(ID); add(listUri,saved.title,"SAMPLE",3);
        play(ROOM,saved,true); // Queue-only must not change the source or start playback.
        topology("RINCON_NEW"); reject(()->play(ROOM,track,false));
        topology(ID); add(currentUri,album.title,"RINCON_AssociatedZPUDN",2);
        try {
            play(ROOM,album,4);
            throw new AssertionError("A changed album must not seek into unrelated music.");
        } catch (MusicCatalog.Queued expected) {}
        topology(ID); add(trackUri,track.title,"RINCON_AssociatedZPUDN",1);
        expect("SetAVTransportURI","ERR716");
        try {
            play(ROOM,track,false);
            throw new AssertionError("Failed transport should be reported separately.");
        } catch (MusicCatalog.Queued expected) {}
        reject(()->play(ROOM,album,0));
        next("A:ALBUM",0,12,albumBody,2,30);
        reject(()->browse(IP,ALBUMS,0,12));
        expect("Browse","ERR701","ObjectID","A:TRACKS:absent");
        require(search(IP,TRACKS,"absent",0,10).total==0,"No match");
        expect("Browse","ERR501");
        reject(()->browse(IP,TRACKS,0,10));
        reject(()->browse(IP,TRACKS,-1,10));
        reject(()->browse(IP,TRACKS,0,1000000));
        reject(()->browse("localhost",ALBUMS,0,1));
    }

    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(s->!"http".equals(s)?null:new URLStreamHandler() {
            protected URLConnection openConnection(URL u) { throw new AssertionError("No proxy"); }
            protected URLConnection openConnection(URL u,Proxy proxy) {
                require(proxy==Proxy.NO_PROXY && IP.equals(u.getHost()) && u.getPort()==1400,"Only selected speaker");
                return new Fixture(u);
            }
        });
        exercise();
        require(pending.isEmpty(),"Skipped expected requests");
        System.out.println("Sonos music library passed "+calls+" scripted SOAP requests.");
    }
}

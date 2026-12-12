package uk.smartdev.wave;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

/** Loopback protocol fixture. No actual Sonos, feed or internet connection required. */
public final class SonosV2Test {
    static final String IP="192.168.55.41", ID="RINCON_000000002301400";
    static final String AV="AVTransport", RC="RenderingControl", GROUP="GroupRenderingControl", CD="ContentDirectory";
    static final String HEAD="<DIDL-Lite xmlns='urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/' "
            +"xmlns:upnp='urn:schemas-upnp-org:metadata-1-0/upnp/' xmlns:dc='http://purl.org/dc/elements/1.1/' "
            +"xmlns:r='urn:schemas-rinconnetworks-com:metadata-1-0/'>";
    static final Queue<Reply> pending=new ConcurrentLinkedQueue<>();
    static final AtomicReference<Throwable> failure=new AtomicReference<>();
    static volatile int count;

    static final class Reply {
        final String service, action, body;
        final String[] fields;
        Reply(String s,String a,String b,String... f) { service=s; action=a; body=b; fields=f; }
    }

    static void expect(String service,String action,String body,String... fields) {
        pending.add(new Reply(service,action,body,fields));
    }

    static void check(boolean test,String why) { if (!test) throw new AssertionError(why); }

    static Element parse(String document) throws Exception {
        DocumentBuilderFactory factory=DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(document.getBytes(StandardCharsets.UTF_8))).getDocumentElement();
    }

    static String field(Element parent,String key) {
        return parent.getElementsByTagNameNS("*",key).item(0).getTextContent();
    }

    static String xml(String input) {
        return input.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;");
    }

    static void inspect(Reply reply, String body) throws Exception {
        Element root=parse(body);
        if (!CD.equals(reply.service)) check("0".equals(field(root,"InstanceID")),"InstanceID");
        for (int i=0;i<reply.fields.length;i+=2) {
            String key=reply.fields[i], expected=reply.fields[i+1];
            if (key.startsWith("metadata.")) {
                Element didl=parse(field(root,"CurrentURIMetaData"));
                check(expected.equals(field(didl,key.substring(9))),"Invalid metadata "+key);
            } else {
                String actual=field(root,key);
                check(expected.equals(actual),key+" expected "+expected+", received "+actual);
            }
        }
    }

    private interface Risk { void run() throws IOException; }
    static void rejected(Risk action) throws IOException {
        try { action.run(); throw new AssertionError("Expected the action to fail"); }
        catch (IOException correct) { }
    }

    static void controls() throws IOException {
        expect("device","","<root><device><modelName>Sonos Beam (Gen 2)</modelName></device></root>");
        check(Sonos.isBeam(IP),"Beam support");
        expect("device","","<root><device><modelName>Sonos Play:1</modelName></device></root>");
        check(!Sonos.isBeam(IP),"Play:1 is not a soundbar");
        expect(RC,"GetMute","<CurrentMute>1</CurrentMute>","Channel","Master");
        check(Sonos.muted(IP),"Read mute");
        expect(RC,"SetMute","","Channel","Master","DesiredMute","0");
        Sonos.muted(IP,false);
        expect(GROUP,"SnapshotGroupVolume","");
        expect(GROUP,"SetRelativeGroupVolume","<NewVolume>23</NewVolume>","Adjustment","-3");
        check(Sonos.adjustGroup(IP,-3)==23,"Relative volume");
        expect(RC,"GetBass","<CurrentBass>-3</CurrentBass>");
        check(Sonos.tone(IP,"Bass")==-3,"Bass");
        expect(RC,"SetTreble","","DesiredTreble","10");
        Sonos.tone(IP,"Treble",21);
        expect(RC,"GetLoudness","<CurrentLoudness>true</CurrentLoudness>","Channel","Master");
        check(Sonos.tone(IP,"Loudness")==1,"Master loudness");
        expect(RC,"SetLoudness","","DesiredLoudness","0","Channel","Master");
        Sonos.tone(IP,"Loudness",0);
        expect(RC,"SetEQ","","EQType","NightMode","DesiredValue","1");
        Sonos.tone(IP,"NightMode",1);
        expect(RC,"GetEQ","<CurrentValue>0</CurrentValue>","EQType","SpeechEnhanceEnabled");
        check(Sonos.tone(IP,"DialogLevel")==0,"Separate speech switch");
        expect(RC,"SetEQ",null,"EQType","SpeechEnhanceEnabled");
        expect(RC,"SetEQ","","EQType","DialogLevel","DesiredValue","1");
        Sonos.tone(IP,"DialogLevel",1);
        expect(RC,"GetEQ",null,"EQType","SpeechEnhanceEnabled");
        expect(RC,"GetEQ","<CurrentValue>1</CurrentValue>","EQType","DialogLevel");
        check(Sonos.tone(IP,"DialogLevel")==1,"Legacy speech switch");
        expect(AV,"SetAVTransportURI","","CurrentURI","x-sonos-htastream:"+ID+":spdif","CurrentURIMetaData","");
        Sonos.tv(IP,ID);
        expect(AV,"Pause",""); Sonos.pause(IP);
        expect(AV,"Next",""); Sonos.next(IP);
        expect(AV,"Previous",""); Sonos.previous(IP);
        expect(AV,"Seek","","Unit","REL_TIME","Target","1:01:04"); Sonos.seek(IP,3664);
        expect(AV,"ConfigureSleepTimer","","NewSleepTimerDuration","0:30:00"); Sonos.sleep(IP,1800);
        expect(AV,"GetRemainingSleepTimerDuration","<RemainingSleepTimerDuration>0:29:58</RemainingSleepTimerDuration>");
        check(Sonos.sleep(IP)==1798,"Timer remaining");
        expect(AV,"ConfigureSleepTimer","","NewSleepTimerDuration",""); Sonos.sleep(IP,0);
        expect(AV,"GetRemainingSleepTimerDuration","<RemainingSleepTimerDuration/>");
        check(Sonos.sleep(IP)==0,"Timer off");
    }

    static void now(String uri,String meta,String duration,String track,String time) {
        expect(AV,"GetTransportInfo","<CurrentTransportState>PLAYING</CurrentTransportState>");
        expect(AV,"GetMediaInfo","<CurrentURI>"+xml(uri)+"</CurrentURI><CurrentURIMetaData>"+xml(meta)+"</CurrentURIMetaData>");
        expect(AV,"GetPositionInfo","<Track>7</Track><RelTime>"+time+"</RelTime><TrackDuration>"+duration
                +"</TrackDuration><TrackURI>trackid</TrackURI><TrackMetaData>"+xml(track)+"</TrackMetaData>");
    }

    static void mode(String value){
        expect(AV,"GetTransportSettings","<PlayMode>"+value+"</PlayMode>");
    }
    static void queueSource(){
        expect(AV,"GetMediaInfo","<CurrentURI>x-rincon-queue:"+ID+"#0</CurrentURI>");
    }
    static void shuffle() throws IOException {
        Sonos.Room room=new Sonos.Room(ID,"Playing room",IP,ID);
        for(String[] pair:new String[][]{{"NORMAL","SHUFFLE_NOREPEAT"},{"REPEAT_ALL","SHUFFLE"},{"REPEAT_ONE","SHUFFLE_REPEAT_ONE"}}){
            for(boolean desired:new boolean[]{true,false}){
                String before=pair[desired?0:1],after=pair[desired?1:0];
                mode(before);queueSource();
                expect(AV,"SetPlayMode","","NewPlayMode",after);
                mode(after);
                Sonos.QueueMode confirmed=Sonos.shuffleQueue(room,desired);
                check(confirmed.name().equals(after) && confirmed.shuffled()==desired,"Repeat-preserving shuffle");
            }
        }
        mode("SHUFFLE");queueSource();
        check(Sonos.shuffleQueue(room,true)==Sonos.QueueMode.SHUFFLE,"Another controller already enabled shuffle");
        mode("NORMAL");queueSource();
        expect(AV,"SetPlayMode","","NewPlayMode","SHUFFLE_NOREPEAT");
        mode("NORMAL");
        check(!Sonos.shuffleQueue(room,true).shuffled(),"Use readback if the speaker ignored the change");
        mode("UNKNOWN");
        rejected(()->Sonos.shuffleQueue(room,true));
        mode("NORMAL");
        expect(AV,"GetMediaInfo","<CurrentURI>x-sonos-htastream:"+ID+":spdif</CurrentURI>");
        rejected(()->Sonos.shuffleQueue(room,true));
        rejected(()->Sonos.shuffleQueue(new Sonos.Room(ID,"Moved room",IP,"RINCON_OTHER"),true));
    }
    static void media() throws IOException {
        String source=HEAD+"<item><dc:title>My station</dc:title></item></DIDL-Lite>";
        String track=HEAD+"<item><dc:title>Rock &amp; roll</dc:title><dc:creator>A &amp; B</dc:creator>"
                +"<upnp:album>Debut</upnp:album><upnp:albumArtURI>/getaa?u=A&amp;v=2</upnp:albumArtURI></item></DIDL-Lite>";
        now("x-rincon-queue:"+ID+"#0","","1:01:02",track,"00:00:30.12");
        Sonos.Now n=Sonos.now(IP);
        check(n.title.equals("Rock & roll") && n.artist.equals("A & B") && n.album.equals("Debut"),"Nested DIDL");
        check(n.state.equals("PLAYING") && n.track==7 && n.position==30 && n.duration==3662,"Playback fields");
        check(n.trackUri.equals("trackid") && n.uri.endsWith("#0") && n.art.equals("http://"+IP+":1400/getaa?u=A&v=2"),"Resolved art URI");
        String song=HEAD+"<item><r:streamContent>TYPE=SNG|TITLE A tune|ARTIST James|ALBUM Live</r:streamContent></item></DIDL-Lite>";
        now("x-sonosapi-radio:station",source,"0:00:00",song,"NOT_IMPLEMENTED");
        n=Sonos.now(IP);
        check(n.title.equals("A tune") && n.artist.equals("James") && n.album.equals("Live"),"Radio tags");
        check(n.position==-1 && n.duration==-1,"Unknown timeline");
        expect(AV,"GetTransportInfo","<CurrentTransportState>PLAYING</CurrentTransportState>");
        expect(AV,"GetMediaInfo","<CurrentURI>x-sonos-htastream:"+ID+":spdif</CurrentURI>");
        check(Sonos.now(IP).title.equals("TV"),"TV label");
        expect(AV,"GetTransportInfo","<CurrentTransportState>NO_MEDIA_PRESENT</CurrentTransportState>");
        expect(AV,"GetMediaInfo","<CurrentURI/>");
        check(Sonos.now(IP).title.isEmpty(),"Idle room");
        String episode="https://cdn.example.org/podcast/ep.m4a?id=1&episode=2";
        expect(AV,"SetAVTransportURI","","CurrentURI",episode,"metadata.title","News & views",
                "metadata.creator","<>","metadata.res",episode,"metadata.class","object.item.audioItem.musicTrack");
        expect(AV,"Play","","Speed","1");
        Sonos.playPodcast(IP,episode,"News & views","<>","https://cdn.example.org/cover.png");
        rejected(()->Sonos.playPodcast(IP,"file:///etc/test","x","x",""));
        rejected(()->Sonos.playPodcast(IP,"http://127.0.0.1:8080/s.mp3","","",""));
        rejected(()->Sonos.playPodcast(IP,"http://user:pass@example.org/s.mp3","","",""));
    }

    static void page(String id, int start, String item,int total,int version) {
        expect(CD,"Browse","<Result>"+xml(HEAD+item+"</DIDL-Lite>")+"</Result><NumberReturned>1</NumberReturned>"
                +"<TotalMatches>"+total+"</TotalMatches><UpdateID>"+version+"</UpdateID>",
                "ObjectID",id,"StartingIndex",Integer.toString(start),"BrowseFlag","BrowseDirectChildren","Filter","*");
    }

    static void queued(int index) {
        expect(AV,"SetAVTransportURI","","CurrentURI","x-rincon-queue:"+ID+"#0");
        expect(AV,"Seek","","Unit","TRACK_NR","Target",Integer.toString(index));
        expect(AV,"Play","","Speed","1");
    }

    static void previewReply(int start,int total) {
        int size=Math.min(10,Math.max(0,total-start));
        StringBuilder rows=new StringBuilder(HEAD);
        // Duplicate songs must still map to distinct transport positions.
        for(int i=0;i<size;i++)rows.append("<item><dc:title>Again</dc:title><res>x-sonos-http:song</res></item>");
        expect(CD,"Browse","<Result>"+xml(rows.append("</DIDL-Lite>").toString())+"</Result><NumberReturned>"+size+
                "</NumberReturned><TotalMatches>"+total+"</TotalMatches><UpdateID>8</UpdateID>",
                "ObjectID","Q:0","StartingIndex",Integer.toString(start),"RequestedCount","10");
    }
    static void preview() throws IOException {
        // track (one-based), total size, expected first position (one-based)
        for(int[] window:new int[][]{{1,1,1},{4,6,1},{1,21,1},{2,21,1},{9,21,8},{15,21,12},{50000,50000,49991}}){
            int track=window[0],total=window[1],first=window[2];
            previewReply(first-1,total);
            Sonos.QueuePage page=Sonos.queuePreview(IP,track,total);
            check(page.total==total && page.items.size()==Math.min(10,total),"Full preview");
            for(int i=0;i<page.items.size();i++)check(page.items.get(i).index==first+i,"Preview position");
        }
        previewReply(14,16);previewReply(6,16);
        check(Sonos.queuePreview(IP,16,0).items.get(0).index==7,"Missing transport count");
        previewReply(2,40);previewReply(10,40);
        check(Sonos.queuePreview(IP,12,12).items.get(9).index==20,"Queue grew before browse");
        previewReply(10,13);previewReply(3,13);
        check(Sonos.queuePreview(IP,12,40).items.get(9).index==13,"Queue shortened before browse");
        previewReply(10,6);
        rejected(()->Sonos.queuePreview(IP,12,40));
        previewReply(10,13);previewReply(3,40);
        rejected(()->Sonos.queuePreview(IP,12,40));
        rejected(()->Sonos.queuePreview(IP,0,8));
    }

    static void library() throws IOException {
        String first="<item><dc:title>One</dc:title><res>x-sonos-http:one</res></item>";
        String second="<item><dc:title>Two</dc:title><dc:creator>Guest</dc:creator><res>x-sonos-http:two</res></item>";
        page("Q:0",0,first,2,17);
        page("Q:0",1,second,2,17);
        List<Sonos.Item> queue=Sonos.queue(IP);
        check(queue.size()==2 && queue.get(1).index==2 && queue.get(1).subtitle.equals("Guest"),"Paginated queue");
        // A long queue preview must not request the earlier 49,990 tracks.
        expect(CD,"Browse","<Result>"+xml(HEAD+first+second+"</DIDL-Lite>")+"</Result><NumberReturned>2</NumberReturned>"
                +"<TotalMatches>50000</TotalMatches><UpdateID>5</UpdateID>",
                "ObjectID","Q:0","StartingIndex","49990","RequestedCount","3");
        page("Q:0",49992,second,50000,5);
        Sonos.QueuePage slice=Sonos.queuePage(IP,49990,3);
        check(slice.total==50000 && slice.items.size()==3 && slice.items.get(2).index==49993 && slice.version.equals("5"),"Queue window with short pages");
        expect(CD,"Browse","<NumberReturned>0</NumberReturned><TotalMatches>50</TotalMatches>",
                "ObjectID","Q:0","StartingIndex","64","RequestedCount","64");
        check(Sonos.queuePage(IP,64,64).items.isEmpty(),"Queue became shorter");
        rejected(()->Sonos.queuePage(IP,0,65));
        rejected(()->Sonos.queuePage(IP,-1,1));
        page("Q:0",7,first,10,2);page("Q:0",8,second,10,3);
        rejected(()->Sonos.queuePage(IP,7,2));
        queued(2); Sonos.playQueue(IP,ID,2);
        expect(AV,"ReorderTracksInQueue","","StartingIndex","1","InsertBefore","3","NumberOfTracks","1","UpdateID","0");
        Sonos.moveQueue(IP,1,2);
        expect(AV,"ReorderTracksInQueue","","StartingIndex","2","InsertBefore","1");
        Sonos.moveQueue(IP,2,1);
        expect(AV,"RemoveTrackRangeFromQueue","","StartingIndex","2","NumberOfTracks","1");
        Sonos.removeQueue(IP,2);
        expect(AV,"RemoveAllTracksFromQueue",""); Sonos.clearQueue(IP);
        String meta=HEAD+"<item><dc:title>A &amp; B</dc:title><upnp:class>object.container.album.musicAlbum</upnp:class></item></DIDL-Lite>";
        String uri="x-rincon-cpcontainer:tracks?id=9&amp;sid=3";
        page("FV:2",0,"<item><dc:title>A &amp; B</dc:title><res>"+uri+"</res><r:resMD>"+xml(meta)+"</r:resMD></item>",1,3);
        Sonos.Item album=Sonos.favourites(IP).get(0);
        check(album.meta.equals(meta) && album.title.equals("A & B"),"Preserve resource metadata");
        expect(AV,"AddURIToQueue","<NumTracksAdded>2</NumTracksAdded><FirstTrackNumberEnqueued>4</FirstTrackNumberEnqueued>",
                "EnqueuedURI","x-rincon-cpcontainer:tracks?id=9&sid=3","EnqueuedURIMetaData",meta,"DesiredFirstTrackNumberEnqueued","0");
        queued(4); Sonos.playItem(IP,ID,album);
        page("R:0/0",0,"<item><dc:title>Radio &amp; More</dc:title><res>http://example.org/live</res></item>",1,4);
        Sonos.Item station=Sonos.radios(IP).get(0);
        expect(AV,"SetAVTransportURI","","CurrentURI","x-rincon-mp3radio://example.org/live","metadata.title","Radio & More");
        expect(AV,"Play",""); Sonos.playItem(IP,ID,station);
        page("Q:0",0,first,2,17);
        page("Q:0",1,second,2,18);
        rejected(()->Sonos.queue(IP));
        expect(CD,"Browse","<NumberReturned>0</NumberReturned><TotalMatches>0</TotalMatches>","ObjectID","Q:0");
        check(Sonos.queue(IP).isEmpty(),"Empty queue");
        expect(CD,"Browse","<NumberReturned>0</NumberReturned><TotalMatches>2</TotalMatches>","ObjectID","Q:0");
        rejected(()->Sonos.queue(IP));
        rejected(()->Sonos.playQueue(IP,ID,0));
        rejected(()->Sonos.tv(IP,"invalid"));
        rejected(()->Sonos.tone(IP,"not-an-action",1));
    }

    static Sonos.Item favourite(String innerId,String type,String description,String resource,String extra) throws IOException {
        String meta=HEAD+"<item id='"+innerId+"'><dc:title>Actual show</dc:title><upnp:class>"
                +type+"</upnp:class>"+extra+"</item></DIDL-Lite>";
        page("FV:2",0,"<item id='FV:2/3'><dc:title>My shortcut</dc:title>"
                +"<upnp:class>object.itemobject.item.sonos-favorite</upnp:class><res>"+xml(resource)+"</res>"
                +"<r:type>"+(resource.isEmpty()?"shortcut":"instantPlay")+"</r:type><r:description>"
                +description+"</r:description><r:resMD>"+xml(meta)+"</r:resMD></item>",1,1);
        Sonos.Item item=Sonos.favourites(IP).get(0);
        check(item.title.equals("My shortcut") && item.referenceTitle.equals("Actual show"),"Resolve nested favourite title");
        check(item.meta.equals(meta),"Never rewrite service metadata");
        return item;
    }
    static void favourites() throws IOException {
        String folder="object.container", track="object.item.audioItem.musicTrack";
        Sonos.Item show=favourite("10052064spotify%3ashow%3aXYZ",folder,"","","");
        check(show.podcast && show.shortcut && show.feed.isEmpty(),"Empty Spotify shortcut can open episodes");
        show=favourite("abc",folder,"Podcast","","<r:feedUrl>https://shows.example.org/list?a=1&amp;b=2</r:feedUrl>");
        check(show.podcast && show.feed.equals("https://shows.example.org/list?a=1&b=2"),"Direct feed with query");
        show=favourite("abc",folder,"Podcast","","<r:feedUrl>http://127.0.0.1/show</r:feedUrl>");
        check(show.podcast && show.feed.isEmpty(),"Private address must fall back to title search");
        check(favourite("id",folder,"","https://feed.example.org/rss.xml?key=xyz","").podcast,"RSS shortcut");
        page("FV:2",0,"<item><dc:title>Unlisted podcast</dc:title><res protocolInfo='http-get:*:application/rss+xml:*'>"
                +"https://example.org/series/123</res></item>",1,1);
        show=Sonos.favourites(IP).get(0);
        check(show.podcast && show.feed.equals("https://example.org/series/123"),"Extensionless feed");
        String signed=HEAD+"<item><dc:title>https://publisher.example.org/list?key=secret</dc:title></item></DIDL-Lite>";
        page("FV:2",0,"<item><dc:title>Public show title</dc:title><r:resMD>"+xml(signed)+"</r:resMD></item>",1,1);
        check(Sonos.favourites(IP).get(0).referenceTitle.equals("Public show title"),"Do not search a signed URL");
        String bbc="x-sonosapi-hls-static:ondemand%7e";
        String series=bbc+"container%7e%7ep00000%7e%7eurn%3abbc%3aradio%3abrand%3ap00000?sid=325&sn=1";
        show=favourite("abc",folder,"",series,"");
        check(show.podcast && show.uri.equals(series),"BBC shows route to episodes without changing URI");
        String episode=bbc+"playable%7e%7em00000%7e%7eurn%3abbc%3aradio%3aepisode%3am00000?sid=325&sn=1";
        check(!favourite("abc",track,"Podcast",episode,"").podcast,"BBC episode remains playable");
        check(!favourite("abc",track,"Podcast","https://example.org/ep.mp3?uid=1","").podcast,"Direct episode remains playable");
        check(!favourite("abc",track,"Podcast","x-sonos-spotify:spotify%3aepisode%3aXYZ?sid=9","").podcast,"Spotify episode");
        check(!favourite("abc",track,"Radio","x-sonosapi-stream:s123?sid=254","").podcast,"Station remains playable");
        check(favourite("abc",folder,"","x-sonosapi-stream:p123?sid=254","").podcast,"TuneIn programme");
        check(favourite("A:ALBUM/Blue%20Sky",folder+".album.musicAlbum","","","").musicId.equals("A:ALBUM/Blue%20Sky"),"Local music album");
        check(favourite("S://library/path",track,"","x-file-cifs://library/path","").musicId.isEmpty(),"Local track stays playable");
        check(favourite("foo",folder,"","x-rincon-playlist:device#A:PLAYLISTS/hits","").musicId.equals("A:PLAYLISTS/hits"),"Imported playlist");
        check(favourite("id",folder,"","file:///jffs/settings/savedqueues.rsq#8","").musicId.equals("SQ:8"),"Local saved queue");
        show=favourite("opaque",folder,"","","");
        check(show.shortcut && !show.podcast && show.musicId.isEmpty(),"Ask before searching for opaque shortcuts");
    }
    public static void main(String[] args) throws Exception {
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            int status=200;
            String result;
            try {
                Reply reply=pending.remove();
                String path=exchange.getRequestURI().getPath();
                if (reply.service.equals("device")) {
                    check(path.equals("/xml/device_description.xml") && "GET".equals(exchange.getRequestMethod()),"GET device XML");
                    result=reply.body;
                } else {
                    String prefix=CD.equals(reply.service)?"/MediaServer/":"/MediaRenderer/";
                    check(path.equals(prefix+reply.service+"/Control"),"Endpoint");
                    String ns="urn:schemas-upnp-org:service:"+reply.service+":1";
                    check(("\""+ns+"#"+reply.action+"\"").equals(exchange.getRequestHeaders().getFirst("SOAPAction")),"Action "+reply.action);
                    ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                    try(InputStream stream=exchange.getRequestBody()) {
                        byte[] data=new byte[512]; int n;
                        while ((n=stream.read(data))!=-1) bytes.write(data,0,n);
                    }
                    inspect(reply,bytes.toString("UTF-8"));
                    if (reply.body==null) {
                        status=500;
                        result="<Fault><errorCode>402</errorCode></Fault>";
                    } else {
                        String tag="u:"+reply.action+"Response";
                        result="<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body><"+tag
                                +" xmlns:u='"+ns+"'>"+reply.body+"</"+tag+"></s:Body></s:Envelope>";
                    }
                }
                count++;
            } catch(Throwable error) { failure.compareAndSet(null,error); result=""; status=500; }
            byte[] data=result.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Connection","close");
            exchange.sendResponseHeaders(status,data.length);
            try(OutputStream out=exchange.getResponseBody()) {out.write(data);}
        });
        server.start();
        try {
            URL fixture=new URL("http://127.0.0.1:"+server.getAddress().getPort()+"/");
            URL.setURLStreamHandlerFactory(s->!"http".equals(s)?null:new URLStreamHandler(){
                protected URLConnection openConnection(URL url) { throw new AssertionError("Missing NO_PROXY"); }
                protected URLConnection openConnection(URL url,Proxy proxy) throws IOException {
                    check(proxy==Proxy.NO_PROXY && IP.equals(url.getHost()) && url.getPort()==1400,"Only target the test speaker");
                    return new URL(fixture,url.getPath()).openConnection(proxy);
                }
            });
            controls(); media(); shuffle(); preview(); library(); favourites();
            check(pending.isEmpty(),"Some expected requests weren't made");
        } finally {
            server.stop(0);
            if (failure.get()!=null) throw new AssertionError("Fixture failure",failure.get());
        }
        System.out.println("Sonos v2 passed "+count+" loopback requests");
    }
}

package uk.smartdev.wave;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import uk.smartdev.wave.MusicCatalog.Entry;
import org.w3c.dom.Element;
import static uk.smartdev.wave.Sonos.*;

/** Stateful, offline ContentDirectory + AVTransport speaker with a pre-existing queue. */
public final class MusicBatchTest {
    private static final String IP="192.168.14.2", ID="RINCON_000000000001400", QUEUE="x-rincon-queue:"+ID+"#0";
    private static final Room ROOM=new Room(ID,"Office",IP,ID);
    private static final String OLD="x-file-cifs://nas/Previous.mp3";
    private static final String TV="x-sonos-htastream:"+ID+":spdif";
    private static final String OPEN="<DIDL-Lite xmlns='urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/' "
            +"xmlns:upnp='urn:schemas-upnp-org:metadata-1-0/upnp/' xmlns:dc='http://purl.org/dc/elements/1.1/'>";
    private static final String END="</DIDL-Lite>";
    private static int calls;
    private static Speaker speaker;
    private static Speaker reset() {return speaker=new Speaker();}
    private static void require(boolean test,String why) {if(!test)throw new AssertionError(why);}
    private interface Op { void run() throws IOException; }
    private static void reject(Op operation) {
        try {operation.run();throw new AssertionError("Expected failure");} catch(IOException expected){}
    }
    private static Entry entry(int n) {
        String uri="x-file-cifs://nas/Harbour%20"+n+".mp3?x=1&v=2";
        String name="Harbour & sea "+n;
        return new Entry("S://nas/"+n,name,"The Band","Summer","",uri,"track",false,200,n,
                OPEN+"<item id='S://nas/"+n+"'><dc:title>"+escaped(name)+"</dc:title><res>"
                +escaped(uri)+"</res></item>"+END);
    }
    private static List<Entry> tracks(int count) {
        List<Entry> list=new ArrayList<>();
        for(int i=0;i<count;i++)list.add(entry(i));
        return Collections.unmodifiableList(list);
    }
    private static Entry album(String id,String kind) {
        return new Entry(id,"Collection","","","","",kind,true,0,0);
    }
    private static String value(String key,Object val) {return "<"+key+">"+escaped(val.toString())+"</"+key+">";}

    private static class Speaker {
        final List<String> queue=new ArrayList<>(Collections.singletonList(OLD));
        final List<Integer> chunks=new ArrayList<>();
        final List<Integer> starts=new ArrayList<>();
        final List<Integer> pages=new ArrayList<>();
        String mode="SHUFFLE", source=QUEUE, leader=ID;
        int seeks,plays,activations,selected=-1,multiError=0,multiCalls,singles;
        long version=3500000000L;
        boolean timeout,changed,partial,reordered;
        int acceptedAtStart,notified;
        String receive(String action,Element e) throws IOException {
            calls++;
            switch(action) {
                case "GetZoneGroupState":
                    return value("ZoneGroupState","<ZoneGroups><ZoneGroup Coordinator='"+leader+"'><ZoneGroupMember "
                            +"UUID='"+ID+"' ZoneName='Office' Location='http://"+IP+":1400/xml/device_description.xml'/>"
                            +"</ZoneGroup></ZoneGroups>");
                case "GetMediaInfo":return value("CurrentURI",source);
                case "SetAVTransportURI":
                    source=field(e,"CurrentURI");activations++;
                    require(QUEUE.equals(source),"Incorrect target");
                    return "";
                case "SetPlayMode":
                    require(QUEUE.equals(source),"Must select the queue before setting NORMAL");
                    mode=field(e,"NewPlayMode");return "";
                case "AddMultipleURIsToQueue":
                case "AddURIToQueue":
                    require("0".equals(field(e,"DesiredFirstTrackNumberEnqueued")) && "0".equals(field(e,"EnqueueAsNext")),
                            "Append only");
                    int first=queue.size()+1;
                    if(action.equals("AddMultipleURIsToQueue")) {
                        multiCalls++;
                        if(multiError!=0)return "error:"+multiError;
                        String id=field(e,"UpdateID");
                        require(id.equals("0") || id.equals(Long.toString(version)),"Incorrect unsigned update id");
                        require(field(e,"ContainerURI").isEmpty() && field(e,"ContainerMetaData").isEmpty(),"No external container");
                        int n=Integer.parseInt(field(e,"NumberOfURIs"));
                        String[] links=field(e,"EnqueuedURIs").split(" ");
                        String[] xml=field(e,"EnqueuedURIsMetaData").split("(?<=</DIDL-Lite>) (?=<DIDL-Lite)");
                        require(links.length==n && n<=16 && xml.length==n,"Chunk size");
                        for(int i=0;i<n;i++) {
                            Element meta=parse(xml[i]).getDocumentElement();
                            require(links[i].equals(field(meta,"res")),"Resource address or order changed");
                            require(field(meta,"title").contains(" & "),"Metadata was escaped incorrectly");
                            if(!partial || i!=n-1)queue.add(links[i]);
                        }
                    } else {singles++;queue.add(field(e,"EnqueuedURI"));}
                    int added=queue.size()-first+1;
                    chunks.add(added);version++;
                    if(timeout)throw new SocketTimeoutException("Lost response");
                    return value("FirstTrackNumberEnqueued",first)+value("NumTracksAdded",added)
                            +value("NewQueueLength",queue.size())+(action.equals("AddURIToQueue")?"":value("NewUpdateID",version));
                case "Browse":
                    int offset=Integer.parseInt(field(e,"StartingIndex"));
                    if(field(e,"ObjectID").equals("Q:0")) {
                        require(offset==1,"Should inspect the first newly appended item");
                        return value("TotalMatches",queue.size())+value("NumberReturned",1)
                                +value("UpdateID",version)+value("Result",OPEN+"<item><res>"+escaped(queue.get(offset))+"</res></item>"+END);
                    }
                    pages.add(offset);
                    require(field(e,"ObjectID").equals("SQ:6") || field(e,"ObjectID").equals("A:ALBUM/7"),"Expected album or playlist");
                    StringBuilder body=new StringBuilder(OPEN);
                    int total=changed && offset>0?6:5;
                    int returned=Math.min(2,total-offset);
                    for(int i=offset;i<offset+returned;i++)body.append("<item id='S://nas/").append(i)
                            .append("'><dc:title>Title ").append(i).append("</dc:title><res>")
                            .append(escaped(entry(i).uri)).append("</res></item>");
                    return value("TotalMatches",total)+value("NumberReturned",returned)+value("Result",body.append(END))
                            +value("UpdateID",reordered && offset>0?4:3);
                case "Seek":
                    require("NORMAL".equals(mode) && "TRACK_NR".equals(field(e,"Unit")),"Unexpected shuffle/seek");
                    selected=Integer.parseInt(field(e,"Target"));seeks++;return "";
                case "Play":
                    require(QUEUE.equals(source) && selected==2 && "NORMAL".equals(mode),"Wrong position or mode");
                    acceptedAtStart=queue.size()-1; plays++;return "";
                default: throw new AssertionError("Unexpected command "+action);
            }
        }
    }
    private static final class Connection extends HttpURLConnection {
        private final ByteArrayOutputStream posted=new ByteArrayOutputStream();
        private String action,reply;
        Connection(URL u){super(u);}
        public boolean usingProxy(){return false;}
        public void connect(){}
        public void disconnect(){}
        public OutputStream getOutputStream() {return posted;}
        public int getResponseCode() throws IOException {
            String header=getRequestProperty("SOAPAction");
            action=header.substring(header.indexOf('#')+1,header.length()-1);
            Element body=parse(posted.toString("UTF-8")).getDocumentElement();
            reply=speaker.receive(action,body);
            return reply.startsWith("error:")?500:200;
        }
        private InputStream data(String body) {return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));}
        public InputStream getErrorStream() {return data("<Fault>"+value("errorCode",reply.substring(6))+"</Fault>");}
        public InputStream getInputStream() {return data("<u:"+action+"Response xmlns:u='urn:test'>"+reply+"</u:"+action+"Response>");}
    }
    private static void alternateLibrary() throws IOException {
        Speaker s=reset();
        Entry playlist=album("plex:playlist:19","playlist");
        List<String> reads=new ArrayList<>();
        List<Entry> songs=MusicBatch.expand(ROOM,playlist,(ip,id,offset,limit)->{
            require(IP.equals(ip) && limit==64,"Wrong location or limit");
            reads.add(id+"@"+offset);
            if(id.equals(playlist.id))return new MusicCatalog.Page(Arrays.asList(
                    album("plex:album:27","album"),entry(35)),2,"rev6");
            require(id.equals("plex:album:27"),"Wrong nested album");
            return new MusicCatalog.Page(tracks(35).subList(offset,Math.min(35,offset+15)),35,"rev6");
        });
        require(songs.size()==36 && s.pages.isEmpty() && reads.equals(Arrays.asList("plex:playlist:19@0",
                "plex:album:27@0","plex:album:27@15","plex:album:27@30")),"Alternate index or pagination");
        reject(()->MusicBatch.expand(ROOM,playlist,(ip,id,o,n)->new MusicCatalog.Page(Collections.emptyList(),2)));
        reject(()->MusicBatch.expand(ROOM,playlist,(ip,id,o,n)->new MusicCatalog.Page(tracks(1),2,"rev"+o)));
        require(s.queue.size()==1,"Reading a collection must not enqueue it");
        for(String source:Arrays.asList(QUEUE,TV)){
            s=reset();
            s.source=source;
            MusicBatch.append(ROOM,songs,new MusicBatch.Progress(){
                public boolean update(int n,int t){require(t==36,"Wrong length");speaker.starts.add(n);return true;}
                public void started(){throw new AssertionError("Append reported a playback start");}
            });
            require(s.starts.equals(Arrays.asList(0,16,32,36)) && s.queue.size()==37 &&
                    s.queue.get(0).equals(OLD),"Lost queue or progress");
            for(int i=0;i<songs.size();i++)require(s.queue.get(i+1).equals(entry(i).uri),"Changed track or order");
            require(s.source.equals(source) && s.mode.equals("SHUFFLE") && s.activations+s.seeks+s.plays==0,
                    "Append changed source, play mode, position or playback");
        }
        s=reset();
        reject(()->MusicBatch.append(ROOM,songs,(n,t)->{if(n==16)speaker.source=TV;return true;}));
        require(s.queue.size()==17 && TV.equals(s.source),"Append must stop on TV takeover");
        s=reset();
        reject(()->MusicBatch.append(ROOM,songs,(n,t)->{if(n==16)speaker.version++;return true;}));
        require(s.queue.size()==17,"Append ignored a simultaneous edit");
        s=reset();
        reject(()->MusicBatch.append(ROOM,songs,(n,t)->n<16));
        require(s.queue.size()==17,"Append ignored cancellation");
        Entry unresolved=new Entry("plex:track:19","Unmapped","","","","plex:track:19","track",false,0,0);
        int before=calls;
        reject(()->MusicBatch.append(ROOM,Arrays.asList(entry(1),unresolved),null));
        reject(()->MusicBatch.play(ROOM,Arrays.asList(unresolved,entry(2)),0,false,null));
        require(calls==before,"Internal catalogue links must not reach the speaker");
    }
    private static void exercise() throws IOException {
        List<Entry> items=tracks(37);
        Speaker s=reset();
        s.source=TV;
        MusicBatch.play(ROOM,items,2,false,new MusicBatch.Progress() {
            public boolean update(int n,int t){require(t==35,"Wrong starting point");speaker.starts.add(n);return true;}
            public void started(){
                require(speaker.plays==1 && speaker.queue.size()==17,"Notify immediately after Play");
                speaker.notified++;
            }
        });
        require(s.queue.get(0).equals(OLD) && s.queue.size()==36,"Existing queue must remain intact");
        require(s.notified==1 && s.acceptedAtStart==16 && s.plays==1 && s.seeks==1,"Start promptly and only once");
        require(s.chunks.equals(Arrays.asList(16,16,3)) && s.starts.equals(Arrays.asList(0,16,32,35)),"Chunk and progress counts");
        for(int i=2;i<37;i++)require(s.queue.get(i-1).equals(items.get(i).uri),"Beginning at chosen song");
        s=reset();
        MusicBatch.play(ROOM,items,13,true,null);
        require(s.queue.size()==38 && s.activations==0 && s.plays==1,"Shuffle is scoped to the new list");
        for(int i=0;i<37;i++)require(items.get(i).uri.equals(entry(i).uri) && s.queue.contains(entry(i).uri),
                "Must not edit source list or lose songs");
        s=reset();
        s.multiError=401;
        MusicBatch.play(ROOM,tracks(6),0,false,null);
        require(s.multiCalls==1 && s.singles==6 && s.acceptedAtStart==1,"Old speaker fallback");
        s=reset();
        List<Entry> mixed=new ArrayList<>(tracks(3));
        mixed.add(1,new Entry("S:4","One","","","","x-file-cifs://nas/Raw Space.mp3","track",false,0,0));
        MusicBatch.play(ROOM,mixed,0,false,null);
        require(s.queue.get(2).endsWith("Raw Space.mp3") && s.singles==2 && s.multiCalls==1,"Literal spaces");
        s=reset();s.multiError=501;
        reject(()->MusicBatch.play(ROOM,items,0,false,null));
        require(s.singles==0 && s.plays==0,"No retry on unclassified errors");
        s=reset();s.timeout=true;
        reject(()->MusicBatch.play(ROOM,items,0,false,null));
        require(s.queue.size()==17 && s.singles==0 && s.plays==0,"No retry after lost acknowledgement");
        s=reset();s.partial=true;
        reject(()->MusicBatch.play(ROOM,items,0,false,null));
        require(s.queue.size()==16 && s.plays==0,"Partial acceptance");
        s=reset();
        reject(()->MusicBatch.play(ROOM,items,0,false,(n,t)->{if(n>0)speaker.leader="RINCON_OTHER";return true;}));
        require(s.seeks==0 && s.plays==0,"Changed group");
        s=reset();
        reject(()->MusicBatch.play(ROOM,items,0,false,(n,t)->{if(n>0)speaker.source=TV;return true;}));
        require(s.activations==0 && s.seeks==0 && s.plays==0,"TV takeover");
        s=reset();
        reject(()->MusicBatch.play(ROOM,items,0,false,(n,t)->{if(n>0)speaker.version++;return true;}));
        require(s.plays==0,"Concurrent queue change");
        s=reset();reject(()->MusicBatch.play(ROOM,items,0,false,(n,t)->n==0));
        require(s.queue.size()==17 && s.plays==0,"Cancel before play");
        s=reset();reject(()->MusicBatch.play(ROOM,items,0,false,(n,t)->n<32));
        require(s.queue.size()==33 && s.plays==1,"Cancel remaining additions");
        s=reset();int before=calls;
        reject(()->MusicBatch.play(ROOM,items,-1,false,null));
        reject(()->MusicBatch.play(ROOM,items,37,false,null));
        reject(()->MusicBatch.play(ROOM,items,0,false,(n,t)->false));
        reject(()->MusicBatch.play(ROOM,Collections.singletonList(album("a","album")),0,false,null));
        require(calls==before,"Validate before touching queue");
        Entry collection=album("SQ:6","playlist");
        List<Entry> playlist=MusicBatch.expand(ROOM,collection);
        require(s.pages.equals(Arrays.asList(0,2,4)) && playlist.size()==5 && playlist.get(4).uri.equals(entry(4).uri),
                "Browse all short pages");
        s=reset();
        require(MusicBatch.expand(ROOM,album("A:ALBUM/7","album")).size()==5,"Open album");
        s.changed=true;reject(()->MusicBatch.expand(ROOM,collection));
        s.changed=false;s.reordered=true;reject(()->MusicBatch.expand(ROOM,collection));
        Thread.currentThread().interrupt();
        try { reject(()->MusicBatch.expand(ROOM,collection)); }
        finally { Thread.interrupted(); }
    }
    public static void main(String[] args) throws IOException {
        URL.setURLStreamHandlerFactory(protocol->!"http".equals(protocol)?null:new URLStreamHandler() {
            protected URLConnection openConnection(URL url) {throw new AssertionError("No proxy");}
            protected URLConnection openConnection(URL url,Proxy proxy) {
                require(proxy==Proxy.NO_PROXY && IP.equals(url.getHost()) && url.getPort()==1400,"Expected selected room");
                return new Connection(url);
            }
        });
        exercise();
        alternateLibrary();
        System.out.println("Sonos playlist and mix tests passed ("+calls+" simulated requests)");
    }
}

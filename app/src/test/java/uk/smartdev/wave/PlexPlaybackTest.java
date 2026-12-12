package uk.smartdev.wave;

import android.os.Looper;
import android.view.View;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import static org.junit.Assert.*;
import static uk.smartdev.wave.MusicScreenTest.*;

/** A song outside the speaker's index still uses the speaker's original SMB transport. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w400dp-h900dp-xxhdpi")
public class PlexPlaybackTest {
    private static final String SERVER="192.168.5.70", ROOM="192.168.5.12";
    private static final String SECTION="<Directory key='8' title='All music' type='artist' scannedAt='100'>"+
            "<Location path='/mnt/music'/></Directory>";
    private static final String TRACKS=track(84999,"Night Train")+track(85000,"Last Stop");
    private static final String ROOT="x-file-cifs://nas/music/Harbour/Beyond/";
    private static final String URI=ROOT+"Last%20Stop.flac";
    private final List<String> writes=new CopyOnWriteArrayList<>(),payloads=new CopyOnWriteArrayList<>(),
            requests=new CopyOnWriteArrayList<>();
    private volatile boolean rebooting;

    private static String track(int key,String title){
        return "<Track ratingKey='"+key+"' type='track' title='"+title+"' grandparentTitle='Harbour' "+
                "parentTitle='Beyond' librarySectionID='8' duration='196000'><Media><Part "+
                "key='/library/parts/"+key+"/file.flac?X-Plex-Token=never-copy' "+
                "file='/mnt/music/Harbour/Beyond/"+title+".flac'/></Media></Track>";
    }
    private String library(URL u)throws IOException{
        requests.add(u.toString());
        if(rebooting)throw new ConnectException("Server restarting");
        String path=u.getPath();
        if(path.equals("/identity"))return "<MediaContainer machineIdentifier='server-1'/>";
        if(path.equals("/library/sections"))return "<MediaContainer>"+SECTION+"</MediaContainer>";
        if(path.equals("/library/metadata/2/children"))return "<MediaContainer>"+TRACKS+"</MediaContainer>";
        if(path.equals("/library/sections/8/all")){
            String query=u.getQuery();
            if(query.contains("type=8"))return "<MediaContainer><Directory type='artist' ratingKey='1' title='Harbour'/></MediaContainer>";
            if(query.contains("type=9"))return "<MediaContainer><Directory type='album' ratingKey='2' "+
                    "title='Beyond' parentTitle='Harbour'/></MediaContainer>";
            if(query.contains("type=10"))return "<MediaContainer>"+TRACKS+"</MediaContainer>";
        }
        if(path.equals("/playlists"))return "<MediaContainer size='0'/>";
        throw new IOException("Unexpected server request");
    }
    private String speaker(String xml){
        String action=xml.split("<u:")[1].split(" ")[0];
        String body;
        if(action.equals("Browse")){
            // There are no Sonos library entries, only an existing queue.
            body=tag(xml,"ObjectID").equals("Q:0")?"<NumberReturned>1</NumberReturned><TotalMatches>5</TotalMatches>":
                    "<NumberReturned>0</NumberReturned><TotalMatches>0</TotalMatches>";
        }else if(action.startsWith("Get"))body=result(action,xml);
        else{
            payloads.add(xml);writes.add(action);
            if(action.equals("AddMultipleURIsToQueue"))
                body="<FirstTrackNumberEnqueued>4</FirstTrackNumberEnqueued><NumTracksAdded>2</NumTracksAdded><NewQueueLength>5</NewQueueLength>";
            else if(action.equals("AddURIToQueue"))
                body="<FirstTrackNumberEnqueued>6</FirstTrackNumberEnqueued><NumTracksAdded>1</NumTracksAdded>";
            else body="";
        }
        return "<s:Envelope xmlns:s='http://schemas.xmlsoap.org/soap/envelope/'><s:Body><u:"+action+
                "Response xmlns:u='urn:test'>"+body+"</u:"+action+"Response></s:Body></s:Envelope>";
    }
    private void emulate(){
        URL.setURLStreamHandlerFactory(protocol->!"http".equals(protocol)?null:new URLStreamHandler(){
            @Override protected URLConnection openConnection(URL u,Proxy p){return openConnection(u);}
            @Override protected URLConnection openConnection(URL u){
                return new HttpURLConnection(u){
                    final ByteArrayOutputStream sent=new ByteArrayOutputStream();
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public void connect(){}
                    public int getResponseCode(){return 200;}
                    public OutputStream getOutputStream(){return sent;}
                    public InputStream getInputStream()throws IOException{
                        String text;
                        if(SERVER.equals(u.getHost()) && u.getPort()==32400 && getRequestMethod().equals("GET"))
                            text=library(u);
                        else if(ROOM.equals(u.getHost()) && u.getPort()==1400)text=speaker(sent.toString("UTF-8"));
                        else throw new IOException("Unexpected destination");
                        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
    }
    @Test public void appendAlbumThenPlayExtraTrackOnSpeaker()throws Exception{
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=c.get();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(300,TimeUnit.MILLISECONDS);
            emulate();
            assertFalse(PlexConfig.enabled(a.house.prefs));
            PlexConfig.Section music=new PlexConfig.Section(Sonos.parse(SECTION).getDocumentElement());
            PlexConfig.create(SERVER,"server-1","Home",PlexConfig.clientId(a.house.prefs),"",music,
                    Collections.singletonMap("/mnt/music","//nas/music")).use(a.house.prefs);
            a.house.prefs.edit().putBoolean(Artwork.ONLINE,false).apply();
            a.house.problem=a.house.busy="";
            a.house.selected="RINCON_A";
            a.house.rooms=Collections.singletonList(new Sonos.Room("RINCON_A","Kitchen",ROOM,"RINCON_A"));
            View root=a.getWindow().getDecorView();
            // Keep the simulated speaker online while the Plex server restarts.
            Runnable listener=a.house.listener;
            a.house.listener=null;
            rebooting=true;
            click(root,"Music");
            java.lang.reflect.Field field=MainActivity.class.getDeclaredField("music");
            field.setAccessible(true);
            MusicScreen screen=(MusicScreen)field.get(a);
            click(root,"Albums");
            await(()->screen.config.retrying() && !screen.loading && !screen.index.state().busy);
            assertTrue(PlexConfig.enabled(a.house.prefs));
            assertNull(find(root,"Try again",null));
            rebooting=false;
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(screen.config.retryDelay()+500,TimeUnit.MILLISECONDS);
            // No manual refresh, login or second navigation to Albums.
            await(()->find(root,"Beyond Harbour",null)!=null && screen.index.state().complete);
            assertTrue(screen.config.status().isEmpty());
            assertTrue(writes.isEmpty());
            click(root,"Beyond Harbour");
            click(root,"Add to queue");
            await(()->!screen.changing && !writes.isEmpty());
            assertEquals(Collections.singletonList("AddMultipleURIsToQueue"),writes);
            assertEquals(ROOT+"Night%20Train.flac "+URI,tag(payloads.get(0),"EnqueuedURIs"));
            assertEquals(3,tab(a));
            click(root,"Back");
            click(root,"Back");
            rebooting=true;
            click(root,"Tracks");
            await(()->screen.config.retrying() && !screen.loading);
            assertNotNull(screen.index.trackFor(URI));
            click(root,"Stream");
            int previous=requests.size();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(screen.config.retryDelay()+500,TimeUnit.MILLISECONDS);
            assertEquals(previous,requests.size());
            rebooting=false;
            click(root,"Music");
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(500,TimeUnit.MILLISECONDS);
            await(()->find(root,"Play Last Stop Harbour  ·  Beyond",null)!=null);
            assertEquals(Collections.singletonList("AddMultipleURIsToQueue"),writes);
            a.house.listener=listener;
            click(root,"Play Last Stop Harbour  ·  Beyond");
            await(()->tab(a)==1);
            await(()->a.musicIndex().state().complete);
            assertNotNull(a.musicIndex().trackFor(URI));
            // Use the same settings action with a running player. The original
            // speaker index is empty, and switching back restores our two songs.
            assertTrue(a.selectLibrary(null,false));
            assertNull(a.activePlex());
            await(()->a.musicIndex().state().complete);
            assertEquals(0,a.musicIndex().state().scanned);
            assertNull(a.musicIndex().trackFor(URI));
            PlexConfig saved=PlexConfig.saved(a.house.prefs);
            assertNotNull(saved);
            assertTrue(a.selectLibrary(saved,false));
            await(()->a.musicIndex().state().complete);
            assertEquals(2,a.musicIndex().state().scanned);
            assertNotNull(a.musicIndex().trackFor(URI));
            assertEquals(1,tab(a));
            assertEquals("RINCON_A",a.house.selected);
            assertEquals(Arrays.asList("AddMultipleURIsToQueue","AddURIToQueue","SetAVTransportURI","Seek","Play"),writes);
            assertEquals(URI,tag(payloads.get(1),"EnqueuedURI"));
            assertEquals("x-rincon-queue:RINCON_A#0",tag(payloads.get(2),"CurrentURI"));
            assertEquals("6",tag(payloads.get(3),"Target"));
            for(String xml:payloads){
                assertFalse(xml.contains("plex:") || xml.contains("X-Plex-Token") || xml.contains(SERVER) ||
                        xml.contains("/library/parts/") || xml.contains("/mnt/music"));
            }
            assertTrue(requests.stream().anyMatch(r->r.contains("/library/sections/8/all?type=10")));
            assertFalse(requests.stream().anyMatch(r->r.contains("/library/parts/")));
            assertNull(StreamService.active);
            assertFalse(PodPlayer.get(a).playing);
        }
    }
}

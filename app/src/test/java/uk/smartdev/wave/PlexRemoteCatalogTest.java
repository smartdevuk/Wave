package uk.smartdev.wave;

import android.content.SharedPreferences;
import android.os.SystemClock;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.json.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Real catalogue, saved profile and audio transport. All HTTPS responses and device keys are simulated. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,shadows=PlexSessionTest.FakeStore.class,instrumentedPackages="uk.smartdev.wave")
public class PlexRemoteCatalogTest {
    private static final String ORIGINAL="https://8.8.8.8:32400",MOVED="https://8.8.4.4:32400";
    private static final String MACHINE="music-7",PROFILE="42",CLIENT="test-phone";
    private static final String BEFORE="first-grant",AFTER="second-grant",ACCOUNT="profile-only";
    private static final String LIBRARY="<Directory key='8' title='Music' type='artist'/>";
    private static final String META="/library/metadata/63",PART="/library/parts/412/1779655251/file.mp3";
    private static final byte[] AUDIO={'I','D','3',0,1,2,3,4};
    @Rule public TemporaryFolder folder=new TemporaryFolder();
    private final List<String> calls=new CopyOnWriteArrayList<>();
    private String listing,metadata,resources;
    private boolean reboot,redirect;
    private int refreshes;

    private static PlexConfig profile(String who,String machine,String section)throws Exception{
        PlexConfig.Section library=new PlexConfig.Section(Sonos.parse(LIBRARY.replace("key='8'","key='"+section+"'")).getDocumentElement());
        assertTrue(library.roots.isEmpty());
        return PlexConfig.create(ORIGINAL,machine,"Shared server",CLIENT,BEFORE,library,
                Collections.emptyMap(),true,who,"Family").remember("account:"+ACCOUNT);
    }

    @Test public void savedRemoteLibraryIsBoundToServerSectionAndProfile()throws Exception{
        SharedPreferences prefs=RuntimeEnvironment.getApplication().getSharedPreferences("remote",0);
        PlexConfig initial=profile(PROFILE,MACHINE,"8");
        initial.use(prefs);
        assertFalse(prefs.getAll().toString().contains(ACCOUNT));
        assertFalse(prefs.getAll().toString().contains(BEFORE));
        PlexConfig saved=PlexConfig.saved(prefs);
        assertNotNull(saved);
        assertTrue(saved.remote && saved.canRenew() && saved.mappings.isEmpty());
        assertEquals(PROFILE,saved.profileId);assertEquals("Family",saved.profileName);
        assertEquals(initial.key,saved.key);
        assertNotEquals(saved.key,profile("43",MACHINE,"8").key);
        assertNotEquals(saved.key,profile(PROFILE,"music-2","8").key);
        assertNotEquals(saved.key,profile(PROFILE,MACHINE,"12").key);
        JSONObject data=new JSONObject(prefs.getString("plex.profile",""));
        data.remove("user");
        prefs.edit().putString("plex.profile",data.toString()).apply();
        assertNull(PlexConfig.saved(prefs));
        assertThrows(IOException.class,()->profile("",MACHINE,"8"));
    }

    private static String track(String id,String section,String path){
        // A shared Plex library need not expose a file path or a location.
        return "<Track type='track' ratingKey='"+id+"' title='Song' librarySectionID='"+section+
                "' thumb='/library/metadata/63/thumb/21'><Media><Part key='"+path+"' duration='180000'/></Media></Track>";
    }
    private static String page(String tracks){return "<MediaContainer>"+tracks+"</MediaContainer>";}

    private void install()throws Exception{
        JSONObject endpoint=new JSONObject().put("address","8.8.4.4").put("port",32400).put("local",false)
                .put("relay",false).put("uri",MOVED);
        resources=new JSONArray().put(PlexLinkTest.server(7).put("owned",false).put("accessToken",AFTER)
                .put("connections",new JSONArray().put(endpoint))).toString();
        URL.setURLStreamHandlerFactory(protocol->!protocol.matches("https?")?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL u){throw new AssertionError("Proxy");}
            protected URLConnection openConnection(URL u,Proxy proxy){
                assertEquals(Proxy.NO_PROXY,proxy);
                return new HttpURLConnection(u){
                    private String xml;
                    public void connect(){}
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public int getResponseCode(){
                        String path=u.getPath(),base=u.getProtocol()+"://"+u.getAuthority();
                        calls.add(base+path);
                        assertEquals("GET",getRequestMethod());assertFalse(getInstanceFollowRedirects());
                        assertEquals(CLIENT,getRequestProperty("X-Plex-Client-Identifier"));
                        String token=getRequestProperty("X-Plex-Token");
                        if(base.equals("https://clients.plex.tv")){
                            assertEquals("/api/v2/resources",path);assertEquals(ACCOUNT,token);
                            refreshes++;xml=resources;return 200;
                        }
                        assertTrue(base.equals(ORIGINAL) || base.equals(MOVED));
                        if(path.equals("/identity")){
                            assertNull(token);
                            if(reboot && base.equals(ORIGINAL))return 503;
                            xml="<MediaContainer machineIdentifier='"+MACHINE+"'/>";
                            return 200;
                        }
                        assertEquals(base.equals(ORIGINAL)?BEFORE:AFTER,token);
                        assertFalse(u.toString().contains(token));
                        if(reboot && base.equals(ORIGINAL))return 503;
                        if(path.equals("/library/sections"))xml=page(LIBRARY);
                        else if(path.equals("/library/sections/8/all"))xml=listing;
                        else if(path.equals(META)){assertNull(u.getQuery());xml=page(metadata);}
                        else if(path.equals(PART)){
                            assertNull(u.getQuery());return redirect?302:200;
                        }else throw new AssertionError(path);
                        return 200;
                    }
                    public String getHeaderField(String key){
                        return "Location".equals(key)?"https://other.invalid/"+AFTER:null;
                    }
                    public String getContentType(){return "audio/mpeg";}
                    public InputStream getInputStream(){
                        return new ByteArrayInputStream(xml==null?AUDIO:xml.getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
    }
    @Test public void freshPartsOnlyFromTheActiveProfileEvenAfterServerRestart()throws Exception{
        install();
        SharedPreferences prefs=RuntimeEnvironment.getApplication().getSharedPreferences("media",0);
        profile(PROFILE,MACHINE,"8").use(prefs);
        PlexConfig config=PlexConfig.saved(prefs);
        PlexCatalog catalog=new PlexCatalog(config);
        config.refreshSection();
        listing=page(track("63","8","/library/parts/400/123/file.mp3")+
                track("64","9",PART)+track("65","8",PART+"?X-Plex-Token=bad")+
                track("66","8","https://other.invalid/song.mp3")+track("67","8","/library/parts/1/../file.mp3"));
        List<MusicCatalog.Entry> songs=catalog.browse("",MusicCatalog.TRACKS,0,10).items;
        assertEquals(5,songs.size());
        MusicCatalog.Entry song=songs.get(0);
        String uri="wave-plex:"+config.key+"/63.mp3";
        assertTrue(song.playable);assertEquals(uri,song.uri);assertEquals(180,song.duration);
        assertTrue(song.meta.isEmpty());
        assertEquals(PlexConfig.ART+config.key+"/library/metadata/63/thumb/21",song.art);
        for(int i=1;i<songs.size();i++)assertFalse(songs.get(i).playable);
        listing=page(track("63/../../","8",PART));
        assertThrows(IOException.class,()->catalog.browse("",MusicCatalog.TRACKS,0,1));

        File dest=new File(folder.getRoot(),"song.mp3");
        PlexConfig other=profile("43",MACHINE,"8");
        calls.clear();
        assertThrows(IOException.class,()->new PlexCatalog(other).download(uri,dest));
        assertThrows(IOException.class,()->other.image(song.art));
        for(String invalid:new String[]{uri+"?token=bad",uri.replace("63","../62"),ORIGINAL+PART,PART})
            assertThrows(IOException.class,()->catalog.download(invalid,dest));
        assertTrue(calls.isEmpty());

        // The response can change between browsing and playback. Check its identity and the part path again.
        for(String bad:new String[]{track("63","9",PART),track("77","8",PART),
                track("63","8",PART+"?arg=test"),track("63","8","//other.invalid/file.mp3"),
                track("63","8",PART.replace(".mp3",".flac"))}){
            calls.clear();metadata=bad;
            assertThrows(IOException.class,()->catalog.download(uri,dest));
            assertEquals(Collections.singletonList(ORIGINAL+META),calls);
            assertFalse(dest.exists());
        }
        metadata=track("63","8",PART);
        calls.clear();redirect=true;
        assertThrows(IOException.class,()->catalog.download(uri,dest));
        assertEquals(Arrays.asList(ORIGINAL+META,ORIGINAL+PART),calls);
        assertFalse(dest.exists());
        calls.clear();redirect=false;
        catalog.download(uri,dest);
        assertEquals(Arrays.asList(ORIGINAL+META,ORIGINAL+PART),calls);
        assertArrayEquals(AUDIO,Files.readAllBytes(dest.toPath()));

        // Temporary downtime preserves the selected profile, then discovery refreshes only the saved machine.
        reboot=true;
        assertThrows(IOException.class,()->catalog.download(uri,dest));
        assertTrue(config.retrying());assertFalse(config.needsSignIn());
        assertEquals(0,refreshes);
        assertArrayEquals(AUDIO,Files.readAllBytes(dest.toPath()));
        SystemClock.sleep(config.retryDelay()+1);
        catalog.download(uri,dest);
        assertEquals(1,refreshes);
        assertEquals(MOVED+PART,calls.get(calls.size()-1));
        assertArrayEquals(AUDIO,Files.readAllBytes(dest.toPath()));
        PlexConfig updated=PlexConfig.saved(prefs);
        assertTrue(updated.remote);assertEquals(MOVED,updated.base);assertEquals(AFTER,updated.accessToken());
        assertEquals(PROFILE,updated.profileId);assertEquals(config.key,updated.key);
        assertTrue(config.status().isEmpty());
    }
}

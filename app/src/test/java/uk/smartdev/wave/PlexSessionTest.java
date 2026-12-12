package uk.smartdev.wave;

import android.content.SharedPreferences;
import android.os.SystemClock;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
import static uk.smartdev.wave.PlexLinkTest.*;

/** Simulated account and LAN, real saved profiles and AES-GCM, in-memory key instead of a phone. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,shadows=PlexSessionTest.FakeStore.class,instrumentedPackages="uk.smartdev.wave")
public class PlexSessionTest {
    @Implements(value=PlexSecrets.class,isInAndroidSdk=false)
    public static class FakeStore {
        @Implementation protected static SecretKey key(boolean create){
            return new SecretKeySpec(new byte[32],"AES");
        }
    }
    private static final String IP="192.168.2.",CLIENT="one-phone",MACHINE="music-7";
    private static final String LIBRARY="<Directory type='artist' key='8' title='Music'><Location path='/storage'/></Directory>";
    private static final String SECTIONS="<MediaContainer>"+LIBRARY+"</MediaContainer>";
    private static final String READ="/library/sections/8/all?type=10";
    private static final String OLD="old-test-grant",NEW="new-test-grant",ACCOUNT="account-test-session";
    private static final String ID="<MediaContainer machineIdentifier='music-7'/>";
    private final AtomicInteger resources=new AtomicInteger(),reads=new AtomicInteger();
    private final CountDownLatch both=new CountDownLatch(2);
    private volatile int cloud=200,location=7;
    private volatile boolean replaced,changed,forget;
    private volatile String accepted=OLD;
    private SharedPreferences prefs;

    private void install(){
        prefs=RuntimeEnvironment.getApplication().getSharedPreferences("session",0);
        URL.setURLStreamHandlerFactory(protocol->!protocol.matches("https?")?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL url){throw new AssertionError();}
            protected URLConnection openConnection(URL url,Proxy proxy){
                return new HttpURLConnection(url){
                    String body;
                    public void connect(){}
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public int getResponseCode()throws IOException{
                        String grant=getRequestProperty("X-Plex-Token");
                        assertEquals(CLIENT,getRequestProperty("X-Plex-Client-Identifier"));
                        if(url.getHost().equals("clients.plex.tv")){
                            assertEquals("https",url.getProtocol());
                            assertEquals("/api/v2/resources",url.getPath());
                            assertEquals(ACCOUNT,grant);resources.incrementAndGet();
                            if(forget)PlexConfig.disable(prefs,true);
                            try{
                                body=new JSONArray().put(server(7).put("accessToken",accepted)
                                        .put("connections",new JSONArray().put(connection(location,"http")))).toString();
                            }catch(Exception e){throw new AssertionError(e);}
                            return cloud;
                        }
                        if(url.getPath().equals("/identity")){
                            assertNull(grant);
                            body=(replaced && !url.getHost().equals(IP+location))?ID.replace(MACHINE,"another-server"):ID;
                            return 200;
                        }
                        assertEquals(IP+location,url.getHost());
                        if(!accepted.equals(grant)){
                            assertEquals(OLD,grant);
                            both.countDown();
                            try{assertTrue(both.await(5,TimeUnit.SECONDS));}
                            catch(InterruptedException e){throw new IOException(e);}
                            return 498;
                        }
                        if(url.getPath().equals("/library/sections")){
                            body=changed?SECTIONS.replace("/storage","/other"):SECTIONS;
                        }else{
                            assertEquals(READ,url.getFile());
                            reads.incrementAndGet();body="<MediaContainer size='0'/>";
                        }
                        return 200;
                    }
                    public InputStream getInputStream(){return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));}
                };
            }
        });
    }

    @Test public void savedConsentSurvivesRebootsButNeverOverridesForget()throws Exception{
        install();
        PlexConfig.Section section=new PlexConfig.Section(Sonos.parse(LIBRARY).getDocumentElement());
        PlexConfig initial=PlexConfig.create(IP+7,MACHINE,"Home",CLIENT,OLD,section,
                Collections.singletonMap("/storage","//nas/music"));
        initial.use(prefs);
        // Open a 2.7 profile with no renewal data. Existing sessions need no new login.
        JSONObject profile=new JSONObject(prefs.getString("plex.profile",""));
        profile.remove("client");profile.remove("renewal");
        prefs.edit().putString("plex.profile",profile.toString()).apply();
        PlexConfig old=PlexConfig.saved(prefs);
        assertFalse(old.canRenew());old.get(READ);
        assertEquals(0,resources.get());
        initial.remember("account:"+ACCOUNT).use(prefs);
        assertFalse(prefs.getAll().toString().contains(ACCOUNT));
        assertFalse(prefs.getAll().toString().contains(OLD));
        PlexConfig saved=PlexConfig.saved(prefs);
        assertTrue(saved.canRenew());assertEquals(initial.key,saved.key);

        // Index and search encounter the same expired grant. One renewal serves both.
        accepted=NEW;
        ExecutorService clients=Executors.newFixedThreadPool(2);
        try{
            Future<?> a=clients.submit(()->saved.get(READ));
            Future<?> b=clients.submit(()->saved.get(READ));
            a.get(12,TimeUnit.SECONDS);b.get(12,TimeUnit.SECONDS);
        }finally{clients.shutdownNow();}
        assertEquals(1,resources.get());assertEquals(3,reads.get());
        assertFalse(prefs.getAll().toString().contains(NEW));
        assertEquals(NEW,PlexConfig.saved(prefs).accessToken());

        // DHCP has reassigned the old address. No token is sent there.
        replaced=true;location=42;
        PlexConfig restarted=PlexConfig.saved(prefs);
        restarted.get(READ);
        assertEquals(2,resources.get());assertEquals(4,reads.get());
        assertEquals("http://"+IP+"42:32400",PlexConfig.saved(prefs).base);
        assertEquals(initial.key,PlexConfig.saved(prefs).key);
        PlexConfig.saved(prefs).get(READ);
        assertEquals(2,resources.get());

        // A changed library root must not silently alter the saved share mapping.
        location=43;changed=true;
        PlexConfig different=PlexConfig.saved(prefs);
        assertThrows(IOException.class,()->different.get(READ));
        assertEquals("Check setup",different.status());
        assertEquals(restarted.base,PlexConfig.saved(prefs).base);

        // Temporary account outage is retried, explicit rejection needs approval.
        changed=false;cloud=503;
        PlexConfig unavailable=PlexConfig.saved(prefs);
        assertThrows(IOException.class,()->unavailable.get(READ));
        assertTrue(unavailable.retrying());
        int before=resources.get();
        assertThrows(IOException.class,()->unavailable.get(READ));
        assertEquals(before,resources.get());
        cloud=401;SystemClock.sleep(65000);
        assertThrows(IOException.class,()->unavailable.get(READ));
        assertEquals("Sign in",unavailable.status());
        assertTrue(PlexConfig.enabled(prefs));

        // Late success after the user forgot the server must not resurrect it.
        forget=true;cloud=200;
        PlexConfig late=PlexConfig.saved(prefs);
        late.get(READ);
        assertFalse(PlexConfig.enabled(prefs));
        assertNull(PlexConfig.saved(prefs));
    }
}

package uk.smartdev.wave;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ListView;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;
import static uk.smartdev.wave.MusicScreenTest.*;

/** Pair a protected Home profile on another network, then reopen after the server moves. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w360dp-h765dp-xxhdpi",shadows=PlexSessionTest.FakeStore.class,
        instrumentedPackages="uk.smartdev.wave")
public class PlexFamilyTest {
    private static final String OWNER="fixture-owner",MEMBER="fixture-member",GRANT="fixture-grant";
    private static final String OLD="8.8.8.8",NEW="8.8.4.4";
    private static final String LIBRARIES="<MediaContainer><Directory type='artist' key='3' title='Books'/>"+
            "<Directory type='artist' key='8' title='Music'/></MediaContainer>";
    private final AtomicInteger switches=new AtomicInteger();
    private volatile boolean moved;

    private static String resource(String ip)throws Exception{
        JSONObject route=new JSONObject().put("local",false).put("relay",false).put("address",ip)
                .put("port",32400).put("uri","https://"+ip+":32400");
        return new JSONArray().put(PlexLinkTest.server(7).put("owned",false).put("accessToken",GRANT)
                .put("connections",new JSONArray().put(route))).toString();
    }
    private void network()throws Exception{
        String first=resource(OLD),afterReboot=resource(NEW);
        URL.setURLStreamHandlerFactory(protocol->!protocol.matches("https?")?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL u){throw new AssertionError();}
            protected URLConnection openConnection(URL u,Proxy proxy){
                assertEquals("https",u.getProtocol());
                return new HttpURLConnection(u){
                    final ByteArrayOutputStream sent=new ByteArrayOutputStream();
                    public void connect(){}
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public OutputStream getOutputStream(){return sent;}
                    public int getResponseCode()throws IOException{
                        if(moved && OLD.equals(u.getHost()))throw new ConnectException();
                        if(u.getPath().endsWith("/switch")){
                            assertEquals("POST",getRequestMethod());
                            assertEquals(OWNER,getRequestProperty("X-Plex-Token"));
                            assertNull(u.getQuery());
                            switches.incrementAndGet();
                            return sent.toString("UTF-8").equals("pin=0234")?200:403;
                        }
                        return 200;
                    }
                    public InputStream getInputStream(){
                        String token=getRequestProperty("X-Plex-Token"),body;
                        switch(u.getHost()+u.getPath()){
                            case "clients.plex.tv/api/v2/pins":
                                body="{\"id\":12,\"code\":\"approveMe\"}";break;
                            case "clients.plex.tv/api/v2/pins/12":
                                body="{\"id\":12,\"authToken\":\""+OWNER+"\"}";break;
                            case "plex.tv/api/v2/user":
                                assertEquals(OWNER,token);body="{\"id\":42,\"title\":\"Parent\"}";break;
                            case "plex.tv/api/home/users":
                                assertEquals(OWNER,token);
                                body="<MediaContainer><User id='43' title='Mum' protected='1'/></MediaContainer>";break;
                            case "plex.tv/api/home/users/43/switch":
                                body="<User id='43' title='Mum' authenticationToken='"+MEMBER+"'/>";break;
                            case "clients.plex.tv/api/v2/resources":
                                assertEquals(MEMBER,token);body=moved?afterReboot:first;break;
                            case OLD+"/identity":case NEW+"/identity":
                                assertNull(token);body="<MediaContainer machineIdentifier='music-7'/>";break;
                            case OLD+"/library/sections":case NEW+"/library/sections":
                                assertEquals(GRANT,token);body=LIBRARIES;break;
                            case OLD+"/library/sections/8/all":case NEW+"/library/sections/8/all":
                                assertEquals(GRANT,token);
                                // No Location or Part.file is exposed to this shared user.
                                body="<MediaContainer size='1' totalSize='1'><Track ratingKey='42' title='One' type='track'>"+
                                    "<Media><Part key='/library/parts/777/123/file.flac'/></Media></Track></MediaContainer>";break;
                            default:throw new AssertionError(u.getHost()+u.getPath());
                        }
                        return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
    }
    private static AlertDialog current(){return ShadowAlertDialog.getLatestAlertDialog();}
    private static void press(String name)throws Exception{
        await(()->current().isShowing() && current().getButton(-1)!=null &&
                name.equalsIgnoreCase(current().getButton(-1).getText().toString()));
        assertTrue(current().getButton(-1).performClick());
    }
    private static void choose(String label)throws Exception{
        await(()->current().isShowing() && current().getListView()!=null);
        ListView menu=current().getListView();
        for(int i=0;i<menu.getCount();i++)if(menu.getItemAtPosition(i).toString().startsWith(label)){
            menu.performItemClick(null,i,i);return;
        }
        fail("Missing choice: "+label);
    }
    private static EditText pin()throws Exception{
        await(()->find(current().getWindow().getDecorView(),"Plex Home PIN",null)!=null);
        assertTrue((current().getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0);
        return (EditText)find(current().getWindow().getDecorView(),"Plex Home PIN",null);
    }

    @Test public void rememberRemoteProfileAcrossAddressChange()throws Exception{
        SharedPreferences prefs=RuntimeEnvironment.getApplication().getSharedPreferences("wave",0);
        network();
        String key;
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=c.get();
            a.librarySettings();
            click(current().getWindow().getDecorView(),"Plex Media Server");
            press("Sign in");
            await(()->Shadows.shadowOf(a).peekNextStartedActivity()!=null);
            Intent browser=Shadows.shadowOf(a).getNextStartedActivity();
            assertEquals("app.plex.tv",browser.getData().getHost());
            press("Continue");
            choose("Mum");
            EditText input=pin();
            assertFalse(input.isSaveEnabled());
            input.setText("23");press("Continue");
            assertNotNull(input.getError());assertEquals(0,switches.get());
            input.setText("2222");press("Continue");
            press("Try again");assertNull(PlexConfig.saved(prefs));
            input=pin();assertEquals(0,input.length());
            input.setText("0234");press("Continue");
            choose("Music");
            // A single remote server requires neither server selection nor a folder dialog.
            press("Use Plex");
            await(()->a.activePlex()!=null);
            PlexConfig config=a.activePlex();
            assertTrue(config.remote);assertTrue(config.mappings.isEmpty());
            assertEquals("Mum",config.profileName);assertEquals("43",config.profileId);
            assertEquals("8",config.section);assertEquals("music-7",config.machine);
            assertEquals("account:"+MEMBER,config.renewalKey());
            assertEquals(GRANT,config.accessToken());
            key=config.key;
            String raw=prefs.getAll().toString();
            for(String secret:new String[]{OWNER,MEMBER,GRANT,"pin=0234","\"0234\""})assertFalse(raw.contains(secret));
        }
        moved=true;
        PlexConfig saved=PlexConfig.saved(prefs);
        assertTrue(PlexConfig.enabled(prefs));assertTrue(saved.remote);
        assertThrows(IOException.class,saved::refreshSection);
        assertTrue(saved.retrying());
        SystemClock.sleep(saved.retryDelay()+1);
        saved.refreshSection();
        assertEquals("",saved.status());
        assertEquals("https://"+NEW+":32400",PlexConfig.saved(prefs).base);
        assertEquals(key,PlexConfig.saved(prefs).key);
        assertEquals(2,switches.get()); // Only the initial incorrect PIN and the accepted PIN.
        MusicCatalog.Entry track=new PlexCatalog(saved).browse("",MusicCatalog.TRACKS,0,1).items.get(0);
        assertEquals("wave-plex:"+key+"/42.flac",track.uri);
    }
}

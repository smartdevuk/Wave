package uk.smartdev.wave;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.ListView;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;
import static uk.smartdev.wave.MusicScreenTest.await;

/** An existing household can opt into renewal without choosing the NAS folders again. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w360dp-h765dp-xxhdpi",shadows=PlexSessionTest.FakeStore.class,
        instrumentedPackages="uk.smartdev.wave")
public class PlexUpgradeTest {
    private static final String LIBRARY="<Directory type='artist' key='8' title='Music'>"+
            "<Location path='/storage'/><Location path='/archive'/></Directory>";
    private static final String ACCOUNT="fixture-account",GRANT="fixture-grant";

    private static void network()throws Exception{
        String resources=new JSONArray().put(PlexLinkTest.server(7).put("accessToken",GRANT)
                .put("connections",new JSONArray().put(PlexLinkTest.connection(42,"https")))).toString();
        URL.setURLStreamHandlerFactory(protocol->!protocol.matches("https?")?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL u){throw new AssertionError();}
            protected URLConnection openConnection(URL u,Proxy proxy){
                return new HttpURLConnection(u){
                    public void connect(){}
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public int getResponseCode(){return 200;}
                    public OutputStream getOutputStream(){return new ByteArrayOutputStream();}
                    public InputStream getInputStream(){
                        String token=getRequestProperty("X-Plex-Token"),body;
                        switch(u.getHost()+u.getPath()){
                            case "clients.plex.tv/api/v2/pins":
                                body="{\"id\":12,\"code\":\"approveMe\"}";break;
                            case "clients.plex.tv/api/v2/pins/12":
                                body="{\"id\":12,\"authToken\":\""+ACCOUNT+"\"}";break;
                            case "plex.tv/api/v2/user":
                                assertEquals(ACCOUNT,token);body="{\"id\":42,\"title\":\"Family\"}";break;
                            case "plex.tv/api/home/users":
                                assertEquals(ACCOUNT,token);body="<MediaContainer/>";break;
                            case "clients.plex.tv/api/v2/resources":
                                assertEquals(ACCOUNT,token);body=resources;break;
                            case "192.168.2.42/identity":
                                assertNull(token);body="<MediaContainer machineIdentifier='music-7'/>";break;
                            case "192.168.2.42/library/sections":
                                assertEquals(GRANT,token);body="<MediaContainer>"+LIBRARY+"</MediaContainer>";break;
                            default:throw new AssertionError(u.getHost()+u.getPath());
                        }
                        return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
    }
    private static AlertDialog current(){return ShadowAlertDialog.getLatestAlertDialog();}
    private static void press(int id,String label)throws Exception{
        await(()->current()!=null && current().isShowing() && current().getButton(id)!=null &&
                label.equalsIgnoreCase(current().getButton(id).getText().toString()));
        assertTrue(current().getButton(id).performClick());
    }

    @Test public void upgradeInPlaceFromManagePlex()throws Exception{
        SharedPreferences prefs=RuntimeEnvironment.getApplication().getSharedPreferences("wave",0);
        Map<String,String> roots=new LinkedHashMap<>();
        roots.put("/storage","//nas/music");roots.put("/archive","//nas/archive");
        PlexConfig old=PlexConfig.create("https://192.168.2.7:32400","music-7","Home","old-client","old-grant",
                new PlexConfig.Section(Sonos.parse(LIBRARY).getDocumentElement()),roots);
        old.use(prefs);
        JSONObject profile=new JSONObject(prefs.getString("plex.profile",""));
        profile.remove("renewal");profile.remove("client");
        prefs.edit().putString("plex.profile",profile.toString()).apply();
        network();
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=controller.get();
            assertFalse(PlexConfig.saved(a.house.prefs).canRenew());
            a.librarySettings();
            press(AlertDialog.BUTTON_NEUTRAL,"Manage Plex");
            await(()->current().getListView()!=null);
            ListView menu=current().getListView();
            int at=0;
            while(at<menu.getCount() && !"Enable automatic renewal".equals(menu.getItemAtPosition(at)))at++;
            assertTrue("Missing automatic renewal option",at<menu.getCount());
            menu.performItemClick(null,at,at);
            await(()->Shadows.shadowOf(a).peekNextStartedActivity()!=null);
            Intent browser=Shadows.shadowOf(a).getNextStartedActivity();
            assertEquals(Intent.ACTION_VIEW,browser.getAction());
            assertEquals("app.plex.tv",browser.getData().getHost());
            assertTrue(browser.getData().getFragment().contains("code=approveMe"));
            assertEquals("old-grant",PlexConfig.saved(prefs).accessToken());
            press(AlertDialog.BUTTON_POSITIVE,"Continue");
            // No server, library, or matching-folder dialogs should be necessary.
            await(()->a.activePlex()!=null && a.activePlex().canRenew());
            assertTrue(PlexConfig.enabled(prefs));
            PlexConfig updated=PlexConfig.saved(prefs);
            assertTrue(updated.canRenew());
            assertEquals(old.key,updated.key);
            assertEquals(old.mappings,updated.mappings);
            assertEquals("https://192.168.2.42:32400",updated.base);
            assertEquals(GRANT,updated.accessToken());
            assertFalse(prefs.getAll().toString().contains(GRANT));
        }
    }
}

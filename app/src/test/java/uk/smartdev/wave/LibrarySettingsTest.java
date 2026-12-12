package uk.smartdev.wave;

import android.app.AlertDialog;
import android.os.Looper;
import android.view.View;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;
import static uk.smartdev.wave.MusicScreenTest.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w360dp-h765dp-xxhdpi")
public class LibrarySettingsTest {
    private final List<String> requests=new CopyOnWriteArrayList<>();
    private volatile String serverId="original";
    private void lan(){
        URL.setURLStreamHandlerFactory(proto->!"http".equals(proto)?null:new URLStreamHandler(){
            protected URLConnection openConnection(URL url,Proxy proxy){return openConnection(url);}
            protected URLConnection openConnection(URL url){
                return new HttpURLConnection(url){
                    public void connect(){}
                    public void disconnect(){}
                    public boolean usingProxy(){return false;}
                    public int getResponseCode(){return 200;}
                    public InputStream getInputStream(){
                        requests.add(url.getPath());
                        assertEquals("192.168.1.52",url.getHost());
                        assertEquals(32400,url.getPort());
                        String data;
                        switch(url.getPath()){
                            case "/identity":
                                data="<MediaContainer machineIdentifier='"+serverId+"'/>";break;
                            case "/library/sections":
                                data="<MediaContainer><Directory key='1' title='Movies' type='movie'/>"+
                                    "<Directory key='2' title='Audio' type='artist'><Location path='//nas/music'/></Directory></MediaContainer>";break;
                            case "/library/sections/2/all":
                                data="<MediaContainer size='1' offset='0' totalSize='85000'>"+
                                    "<Track ratingKey='345' title='Sun' type='track'><Media><Part file='//nas/music/Artist/Archive/Sun #2.flac'/></Media></Track></MediaContainer>";break;
                            default: throw new AssertionError(url.getPath());
                        }
                        return new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8));
                    }
                };
            }
        });
    }
    private static AlertDialog current(){return ShadowAlertDialog.getLatestAlertDialog();}
    private static View window(){return current().getWindow().getDecorView();}
    private static void press(int code,String text)throws Exception{
        await(()->current().isShowing() && current().getButton(code)!=null && text.equalsIgnoreCase(current().getButton(code).getText().toString()));
        assertTrue(current().getButton(code).performClick());
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    private static void select(String prefix){
        ListView list=current().getListView();
        for(int i=0;i<list.getCount();i++){
            if(list.getItemAtPosition(i).toString().startsWith(prefix)){
                list.performItemClick(null,i,i);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                return;
            }
        }
        fail(prefix);
    }
    @Test public void manualSetupIsOptInAndReversible()throws Exception{
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=c.get();Shadows.shadowOf(Looper.getMainLooper()).idleFor(250,TimeUnit.MILLISECONDS);
            lan();
            assertFalse(PlexConfig.enabled(a.house.prefs));
            click(a.getWindow().getDecorView(),"Settings and help");select("Music source");
            assertNotNull(find(window(),"Sonos music library, selected",null));
            click(window(),"Plex Media Server");
            press(-3,"Manual");
            assertTrue(requests.isEmpty());
            EditText server=(EditText)find(window(),"Server address",null);
            server.setText("http://public.example.org/");
            press(-1,"Connect");assertNotNull(server.getError());assertTrue(requests.isEmpty());
            server.setText("192.168.1.52");
            press(-1,"Connect");
            await(()->find(window(),"Sonos folder",null)!=null);
            EditText share=(EditText)find(window(),"Sonos folder",null);
            assertEquals("//nas/music",share.getText().toString());
            share.setText("C:/music");
            press(-1,"Check tracks");assertNotNull(share.getError());
            share.setText("//nas/music");press(-1,"Check tracks");
            await(()->current().getButton(-1)!=null && "Use Plex".equals(current().getButton(-1).getText().toString()));
            String msg=((TextView)current().findViewById(android.R.id.message)).getText().toString();
            assertTrue(msg,msg.contains("85,000") && msg.contains("//nas/music/Artist/Archive/Sun #2.flac"));
            assertFalse(PlexConfig.enabled(a.house.prefs));
            press(-1,"Use Plex");
            assertTrue(PlexConfig.enabled(a.house.prefs));assertEquals("Audio",a.activePlex().name);
            assertEquals(0,tab(a));
            a.librarySettings();click(window(),"Sonos music library");
            assertFalse(PlexConfig.enabled(a.house.prefs));assertNull(a.activePlex());
            assertNotNull(PlexConfig.saved(a.house.prefs));
            a.librarySettings();click(window(),"Plex Media Server");
            assertEquals("Audio",a.activePlex().name);
            // The NAS server was reassigned. An identity mismatch must stop before reading the library.
            serverId="other";requests.clear();
            try{a.activePlex().get("/library/sections");fail();}catch(IOException expected){}
            assertEquals(Collections.singletonList("/identity"),requests);
            a.librarySettings();press(-3,"Manage Plex");select("Forget server");
            press(-1,"Forget");
            assertFalse(PlexConfig.enabled(a.house.prefs));assertNull(PlexConfig.saved(a.house.prefs));
        }
    }
}
